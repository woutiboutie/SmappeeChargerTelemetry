# 0007. Deriving energy consumption from the cumulative register

- **Status:** Accepted
- **Date:** 2026-11-26

## Context

Required endpoint: *"Energy consumed (Wh) for a charger over a given time range: derived from the cumulative
active-energy register, using the latest known reading for each interval."*

What makes it harder:
- Intervals can be missing (charger offline without buffering, rejected samples, not yet replayed).
- The register can drop after a meter swap, starting again at 0 or at the new meter's own count
  (*Clarification*). The charger doesn't signal this.
- A jump up can also be a meter swap (new meter with a higher count), or bad data.
- The case is bitemporal, so the caller may want the energy *as we believed it at time T*.

## Decision

`GET /api/v1/chargers/{id}/energy?from=…&to=…[&asOf=…]` computes:

1. Load the **belief series** as of `asOf` (default: now) for readings labelled `from … to` (both inclusive)
   that have an `energyWh` value (ADR 0001 query). `from` and `to` are instants on 5-minute boundaries (`400`
   otherwise), `to − from ≤ 31 days`. The result is the energy used between the instants `from` and `to`
   (ADR 0006), i.e. over `(to − from) / 5 min` intervals.
2. Walk the series keeping a **baseline**: the last reading we accepted. For each next reading `r`:
   `Δ = E(r) − E(base)`, `limit = ratedPowerW × (t(r) − t(base))` in hours.
   - `0 ≤ Δ ≤ limit` → **accept**: contributes `Δ`, `r` becomes the baseline.
   - otherwise `r` is a discontinuity *or* a one-reading glitch. Look at the reading after it, `n`:
     - if `n` exists and `0 ≤ E(n) − E(base) ≤ ratedPowerW × (t(n) − t(base))`, the series returns to where it
       was: `r` is an **outlier**, listed in `excluded` (reason `SPIKE` or `DIP`). The baseline stays, and
       `n` is evaluated against it next.
     - else it's a real discontinuity: `Δ < 0` → **reset** (listed in `resets`), `Δ > limit` →
       **implausible jump** (listed in `excluded`, reason `JUMP`). Contributes `0`, `r` becomes the baseline.

   `ratedPowerW` is the larger of the two readings' stored effective ratings (ADR 0013). If neither has one,
   the upper bound is skipped for that pair (only resets are detected).
3. `energyWh = Σ contributions`.

**Why the baseline and the look-ahead.** A plain pairwise walk (`E[i+1] − E[i]` for each neighbour pair)
gets single bad readings wrong in both directions:
- *Dip* `100 000 → 50 000 → 100 400`: pairwise sees a reset (contributes 0) and then a +50 400 step. On a
  22 kW charger over 5 minutes that's still above 1 833 Wh and excluded; but for a smaller dip,
  `100 000 → 99 000 → 100 400`, the +1 400 step is plausible and gets counted: **1 000 Wh over-counted**
  by one glitch. A trusted manual correction that doesn't fit its neighbours (ADR 0003) is exactly such a
  dip.
- *Spike* `100 000 → 900 000 → 100 400`: pairwise excludes the jump and then records a phantom meter reset,
  dropping the 400 Wh that was really used.

With the baseline both become one excluded outlier, and `100 000 → 100 400` counts 400 Wh.

This continuity check runs at **read time** on the series being queried, independent of the flags stored at
ingest (ADR 0005). The answer therefore doesn't depend on the order samples arrived in.

**Gaps don't lose energy.** Deltas span between whatever consecutive readings exist, so a missing interval
loses resolution, not energy. If the boundary readings at `from` or `to` are missing, the computation uses the
nearest readings inside the range and says so.

**The response is explicit about coverage:**

```json
{
  "chargerId": "charger-001",
  "from": "2026-11-26T00:00:00Z",
  "to":   "2026-11-26T12:00:00Z",
  "asOf": "2026-11-26T15:42:10.123456Z",
  "energyWh": 41350,
  "complete": false,
  "firstReading": { "intervalStart": "2026-11-26T00:00:00Z", "energyWh": 1523400 },
  "lastReading":  { "intervalStart": "2026-11-26T11:55:00Z", "energyWh": 14870 },
  "coverage": { "expectedReadings": 145, "presentReadings": 139, "missingReadings": 6 },
  "resets":   [ { "intervalStart": "2026-11-26T08:15:00Z", "fromWh": 1550000, "toWh": 120 } ],
  "excluded": [ ]
}
```

Here: `(1 550 000 − 1 523 400) + (14 870 − 120) = 26 600 + 14 750 = 41 350` Wh. The pair across the reset
contributes nothing. `complete` is `true` only when readings exist at both `from` and `to`. In this example
the 12:00 reading is missing, so the total covers 00:00–11:55 and says so. `coverage` counts *readings*
(register values), not intervals: 12 hours have 144 intervals but 145 readings.

If fewer than two readings exist in the range: `200` with `energyWh: null` and the coverage block. That's not
an error (the charger exists, there just isn't enough data), and it's not `0` (that would claim nothing was
used).

## Consequences

- A reset under-reports by the energy used between the two readings around it (we don't know what the new
  meter started at). Normally that's one interval. If the reset falls inside a gap, it's the whole gap: a
  4-hour outage with a meter swap in it loses up to 4 hours. The `resets` entry shows both timestamps, so the
  size of the hole is visible.
- **Over-counting is bounded, not impossible.** The look-ahead handles a *single* bad reading. A dip that
  lasts two or more readings and then recovers is read as a reset followed by plausible growth, which
  over-counts by up to the depth of the dip (at most `ratedPowerW ×` the time it took to recover). Each such
  case appears in `resets`. Wider look-ahead would narrow this at the cost of a more complex rule.
- Rated power is the only physical bound we use, and it's the charger's own claim (ADR 0013). A charger that
  under-reports gets real energy excluded. One that over-reports loosens its own check. Both are visible
  (`excluded`, `RATED_POWER_CHANGED`).
- `asOf` makes billing-style questions answerable ("what did we report on the 1st?").
- Cost is O(n) over the interval count. A month at 5-minute resolution is about 8 640 rows per charger. Fine
  without pre-aggregation, hence the 31-day cap. Without the cap one request for a year (~105 000 rows plus
  their revisions) would hold a pooled connection that ingest needs. At scale: daily rollups maintained on
  ingest, which lift the cap.

## Alternatives considered

- **`E(to) − E(from)`.** Wrong across any reset, and undefined when a boundary reading is missing.
- **Assume a reset goes to 0, i.e. contribute `E[i+1]`.** The clarification says a new meter may start "from
  what was already there". Then we would over-count by the whole lifetime count of the new meter.
- **Interpolate missing boundaries.** More precise for partial ranges, but invents data. Reporting coverage
  is more honest for an API.
- **Plain pairwise deltas.** Simpler, but a single glitch causes a phantom reset or an over-count (see
  above).
- **Use stored ingest-time flags to decide exclusions.** Depends on arrival order (ADR 0005). Read-time
  evaluation doesn't.
