# 0013. Charger metadata in every push

- **Status:** Accepted
- **Date:** 2026-11-26

## Context

The implausible-jump check (ADR 0005) and the energy exclusions (ADR 0007) need the charger's rated power: a
22 kW charger can't add more than 22 kW × 5 min ≈ 1 833 Wh in one interval. Until now that rating came from a
seeded backend table, with a 22 kW default for unknown chargers. That was an assumption, and it needed manual
provisioning for every new charger.

The charger knows its own rating, so it can tell us. Two things to keep in mind:

- **We're asking the device we police for its own bound.** A charger that sends garbage measurements can also
  send a garbage rating. `ratedPowerW = 1 000 000 000` would switch off the jump check.
- **Ratings legitimately change.** An installer can limit a 22 kW charger to 11 kW for a weak grid
  connection, or a configuration update can change it.

## Decision

**Every push carries a `charger` object** describing the charger at the moment of the push:

```json
{
  "charger": { "ratedPowerW": 11000, "firmwareVersion": "2.4.1" },
  "samples": [ { "timestamp": "…", "sequence": 18234, "energyWh": 1564630, "temperatureC": 31.5 } ]
}
```

| Field | Type | Contract |
|---|---|---|
| `ratedPowerW` | integer, W | Chargers must send it |
| `firmwareVersion` | string | Optional, for diagnosing which firmware produces garbage |

It's sent once per push, not per sample. It describes the charger's state, not a measurement, and repeating it
across a 500-sample backfill adds nothing.

**Validity.** `ratedPowerW` is valid when it's an integer within `ratedPowerMinW … ratedPowerMaxW` (Config
Admin; default 1 000 … 350 000 W, from the smallest AC charger up to DC fast charging). Narrow this to the real
fleet in production, e.g. ≤ 22 000 W for an AC-only fleet.

**Effective rating for the batch** (decided inside the per-charger transaction, ADR 0010):

1. **Reported and valid** → use it. If no rating is registered yet (first push, or every earlier push had an
   invalid one), store it without a flag: that's the first known rating, not a change. If it differs from a
   registered rating, update `charger.rated_power_w`, set `rated_power_changed_at`, flag the batch's samples
   `RATED_POWER_CHANGED` and log at INFO.
2. **Missing or invalid** → flag the samples `RATED_POWER_INVALID` and fall back to the last valid registered
   rating. On a first push there's nothing to fall back to: the effective rating is `NULL` and the jump check is
   skipped for those samples. The flag says so.

The registry never stores an invalid value. That's why registration (ADR 0010) inserts the charger row
**without** a rating and core sets it afterwards through this rule: an upsert that wrote the reported value
directly would store an unvalidated rating on the first push.

**Bad metadata never rejects a batch.** The measurements stand on their own (same idea as ADR 0005). A
misconfigured rating costs us a plausibility check, not data.

**The effective rating is stored on each revision** (`sample_revision.rated_power_w`). Read-time energy checks
then use the rating that was valid when each reading arrived, and `asOf` queries stay reproducible. For a pair
of consecutive readings, ADR 0007 uses the larger of the two ratings, so a rating change doesn't cause false
exclusions.

**Registration.** An unknown charger is registered by its first *accepted* push (a `400`/`422` rolls back
before anything is written), with the rating it reports if that's valid. There's no seed script and no
22 kW default. Without authentication (out of scope) anyone can register any id; at scale this needs a
rate limit or a provisioning check.

## Consequences

- Removes the "static rating, 22 kW default" assumption. New chargers need no provisioning.
- Derating and other rating changes are handled, and visible through the flag, `rated_power_changed_at` and
  the log.
- **The trust problem is mitigated, not solved.** A charger that lies *within* the sanity range loosens its own
  check (over-reporting) or gets real energy excluded (under-reporting). The sanity range, the change flag and
  the log are the defences. In a real fleet, cross-check with the installation/asset database: a configured
  rating wins and a mismatch is flagged. Deferred.
- A backfill batch that spans a rating change applies the *current* rating to all its samples. Rare, and
  visible through `RATED_POWER_CHANGED`.
- 4 extra bytes per revision.
- The `charger` object is where more device facts can go later. A **meter serial number** would be the most
  valuable one: it would turn meter swaps from inferred (a register drop) into explicit events. Whether
  chargers can report it is a question for Smappee.

## Alternatives considered

- **Backend registry only (previous design).** A source we control and trust, but it needs provisioning,
  needs a default for unknown chargers, and can't see derating.
- **Metadata on every sample.** Exact when the rating changes during a backfill, but repeats the same value
  hundreds of times for a very rare case.
- **Reject the batch (`422`) when the rating is invalid.** A charger with a broken configuration would have
  every push rejected and lose data once its buffer overflows. A metadata bug shouldn't block measurements.
- **Trust the reported rating without bounds.** One absurd value disables the jump check for that charger.
