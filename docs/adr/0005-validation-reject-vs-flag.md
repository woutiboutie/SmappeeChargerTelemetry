# 0005. Validation: reject structurally invalid data, flag implausible data

- **Status:** Accepted
- **Date:** 2026-11-26

## Context

The case lists garbage to defend against: negative energy, a decreasing cumulative register, implausible
jumps and malformed payloads. Its first instinct is "log it and reject it".

*Clarifications* that change this:
- Meters **do** get replaced (the meter is a component in the charger and sometimes fails). The new meter
  starts at 0 or at whatever it already showed. **The charger doesn't know this happened.** So a decreasing
  register can be real.
- Unrealistic data should be **stored but marked suspicious**.
- No 1% margin on the power limit is needed.
- Temperature and energy can be judged **independently**. Chargers throttle on temperature, so an odd
  temperature doesn't make the energy value wrong.
- An incomplete sample (e.g. energy without temperature) is valid.

So "reject" is the wrong default for anything that might be a real-world event.

## Decision

Two tiers.

### Tier 1 — hard rules → reject the batch (`400` / `422`, ADR 0004)

Violating any of these means the sample can never be stored meaningfully:

| Code | Rule |
|---|---|
| `MALFORMED` (400) | Request-level only: not valid JSON, body not an object, `samples` missing/empty/not an array (ADR 0004) |
| `MISSING_FIELD` | `timestamp` or `sequence` absent |
| `INVALID_TYPE` | A field has the wrong JSON type, `timestamp` isn't ISO-8601 with an offset, or `energyWh` / `sequence` isn't an integer that fits a signed 64-bit value |
| `NO_MEASUREMENT` | Both `energyWh` and `temperatureC` absent |
| `NEGATIVE_ENERGY` | `energyWh < 0`. A register is unsigned and a meter reset goes to 0, never below |
| `NEGATIVE_SEQUENCE` | `sequence < 0` |
| `FUTURE_TIMESTAMP` | `timestamp` more than `futureToleranceSeconds` (default 300) after server time |
| `TIMESTAMP_TOO_OLD` | `timestamp` more than `maxSampleAge` (default `P90D`) before server time. Catches a charger whose RTC fell back to 1970 after a power loss, and keeps values inside `DATETIME`'s range. 90 days is well beyond the 7-day charger buffer and leaves room for late manual corrections |
| `TEMPERATURE_NOT_PHYSICAL` | Outside −273.15 °C … 1000 °C, i.e. a sensor fault rather than a hot charger |

Every Tier-1 code except `MALFORMED` is reported per sample in a `422` (ADR 0004).

### Tier 2 — plausibility rules → store with `quality_flags`

| Flag | Rule |
|---|---|
| `REGISTER_DECREASE` | `energyWh` lower than the believed value of the nearest earlier interval, or higher than the nearest later one. Likely a meter swap or a manual correction |
| `IMPLAUSIBLE_JUMP` | Increase vs. the nearest earlier interval exceeds the effective `ratedPowerW × elapsedHours` (no margin) |
| `RATED_POWER_INVALID` | `charger.ratedPowerW` missing or outside the sanity range. Last valid rating used, or jump check skipped (ADR 0013) |
| `RATED_POWER_CHANGED` | Reported rating differs from the registered one, e.g. derating (ADR 0013) |
| `TEMPERATURE_OUT_OF_RANGE` | Outside the configured operating range (default −40 °C … 90 °C) |
| `CLOCK_DRIFT` | Timestamp not on a 5-min boundary and snapped by more than `driftFlagSeconds` (ADR 0006) |
| `OUT_OF_ORDER_SEQUENCE` | `sequence` lower than the current belief's for that interval (ADR 0003) |
| `SEQUENCE_RESET` | `sequence` lower than the charger's highest sequence so far, for a *later* interval than that one was emitted for. Points at a counter reset (ADR 0002) |
| `MISSING_ENERGY` / `MISSING_TEMPERATURE` | Incomplete sample (informational) |

Rules notes:
- **Neighbours are found by belief, not by arrival order.** "Nearest earlier interval" means the closest
  `interval_start` before this one that has an energy value, under the current belief. With gaps, the elapsed
  time grows and so does the allowed jump. That's why a 4-hour offline gap isn't flagged.
- **The belief includes the batch itself.** The checks run on the stored belief *merged with the batch's own
  `CREATED` samples* (same precedence rule, ADR 0003). In a 48-sample backfill, sample 17's earlier neighbour
  is sample 16 of the same batch, not the last stored reading from before the outage. Otherwise every
  backfill sample would be checked against one stale reading with an ever-growing allowance, and a spike in
  the middle of a backfill would never be flagged. The store loads the belief for the batch's interval span
  plus the nearest stored reading on each side.
- **Rated power** is reported by the charger in every push, bounded by a sanity range and tracked in the
  `charger` table (ADR 0013). Unknown chargers are registered by their first push.
- Flags are **per revision**, evaluated against what the backend knew **at ingestion**. They're an audit
  annotation ("we already found this odd when it arrived"). Stored flags are never rewritten when later
  arrivals change the neighbourhood (append-only, ADR 0001). Derived values such as energy re-evaluate
  continuity on the queried series at read time (ADR 0007), so they stay correct regardless of arrival order.

All thresholds live in OSGi configuration (`telemetry.validation` PID), not in code.

## Consequences

- A meter swap no longer gets rejected forever. The data lands, flagged, and energy totals handle it.
- Nothing plausible is ever lost. A wrongly flagged sample costs a flag, not data.
- Consumers have to respect the flags. The API returns them on every reading, and the energy endpoint reports
  which deltas it excluded.
- Ingest-time flags depend on arrival order: the same data arriving in another order can be flagged
  differently. Accepted, documented, and kept away from derived numbers.
- `NEGATIVE_ENERGY` is still a hard reject, which slightly goes against "no need to reject data". We think
  it's defensible: no physical event produces a negative register.

## Alternatives considered

- **Reject every decrease and implausible jump (the case's literal reading).** Loses real data after every
  meter swap, and a buffering charger would keep retrying or have to drop it. Contradicts the clarification.
- **Accept everything, validate nothing.** Poisons derived values and gives no signal.
- **Re-flag neighbours on every insert.** Means mutating stored rows or keeping a second, mutable flag table.
  More moving parts than the timebox allows. Read-time evaluation gets the same correctness for derived values.
