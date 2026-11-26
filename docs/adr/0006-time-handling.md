# 0006. Time handling: UTC, interval-start labels, snapping clock drift

- **Status:** Accepted
- **Date:** 2026-11-26

## Context

- *Clarification:* a sample's timestamp is the **start** of the 5-minute interval it describes.
- *Clarification:* what to do with timestamps that aren't on a 5-minute boundary (clock drift) is up to us.
- "Today at 14:00" is ambiguous without a time zone, and Belgium switches between UTC+1 and UTC+2 (DST).
- Transaction time must be one consistent value per batch, so "as of T" can never see half a batch.

## Decision

**Storage and API are UTC.**
- `interval_start` is `DATETIME` holding UTC, always aligned to `:00, :05, … :55`.
- `recorded_at` is `DATETIME(6)` UTC, taken **once per batch** and shared by the `ingest_batch` row and all
  its revisions. It is stamped **after the charger lock is acquired** (ADR 0010), from the **database clock**,
  and is monotonic per charger:
  `recorded_at = GREATEST(UTC_TIMESTAMP(6), charger.last_push_at + INTERVAL 1 MICROSECOND)`.
  - *After the lock*, so the batch that is processed later always gets the later timestamp. Stamped before
    the lock, a push that waited for a concurrent push of the same charger would carry the earlier time
    although it saw (and was classified against) the other one's data, and "most recently received wins"
    (ADR 0003) would pick the wrong revision.
  - *Database clock*, so several backend replicas (architecture, scaling) share one clock instead of
    trusting each JVM's NTP.
  - *Monotonic*, so even a database clock step backwards can't reorder one charger's revisions.
- **Settle window.** A batch is stamped before it commits. Until it commits, a query with `asOf` just after
  its `recorded_at` doesn't see it; after the commit, the same query does. The window is bounded by the
  longest an ingest transaction can stay open (lock wait + statement timeouts, ADR 0010: about 10 s).
  "As of T" answers are reproducible once `T` is older than that.
- JDBC session time zone is pinned to UTC (`connectionTimeZone=UTC`, `forceConnectionTimeZoneToSession=true`)
  and the JVM runs with `-Duser.timezone=UTC`, so no implicit conversion happens anywhere.

**API timestamps are ISO-8601 with an explicit offset** (`2026-11-26T14:00:00+01:00` or `...Z`). Requests with
a local date-time and no offset get `400`: we won't guess which 14:00 the caller meant. Responses are always
in `Z`.

**Interval semantics.** The register value labelled `T` is the register reading at instant `T`. Energy used
*during* `[T, T+5m)` is therefore `E(T+5m) − E(T)` (ADR 0007).

*Assumption, to confirm with Smappee.* The clarification says the timestamp is the start of the interval the
sample *describes*. A cumulative register can only describe `[T, T+5m)` once that interval is over, which
suggests the value is read at `T+5m` and pushed then, labelled `T`. That reading also fits the case's
"provisional value later superseded by the authoritative one". Our choice (read at `T`) keeps labels and
instants identical, so `from`/`to` in the API are plain instants. If Smappee confirms the other reading, the
change is contained: the simulator emits the reading for `T` at `T+5m`, and the energy computation shifts its
baseline by one label (`E(to−5m) − E(from−5m)` for `[from, to)`). Storage, precedence and idempotency are
unaffected.

**Clock drift: snap to the nearest boundary, keep the original.**
- `interval_start = round(reported_at, 5 min)` (half-up). The raw timestamp is kept in `reported_at`.
- If the snap moved the timestamp by more than `driftFlagSeconds` (default 30 s), add `CLOCK_DRIFT` (ADR 0005).
- Timestamps more than `futureToleranceSeconds` (default 300 s) ahead of server time are rejected
  (`FUTURE_TIMESTAMP`). Old timestamps are fine, that's what backfill is, up to `maxSampleAge` (default
  90 days, `TIMESTAMP_TOO_OLD`). That bound catches a charger whose clock fell back to 1970.

## Consequences

- One time zone everywhere removes the whole class of DST bugs in storage and comparisons.
- Clients must state their offset. Slightly less convenient, but correct across DST changes.
- Drifting chargers keep reporting instead of being rejected. Their data stays usable, and the drift is
  visible through the flag and `reported_at`.
- A charger drifting by more than 2.5 minutes lands in the neighbouring interval. If two emissions snap to
  the same interval, the later one becomes a revision of the earlier one. Flagged, and rare for a charger
  with NTP.

## Alternatives considered

- **Reject unaligned timestamps.** Drift of a few seconds is normal, and rejecting would throw away good energy
  data over a cosmetic problem.
- **Floor instead of round.** A sample sent at 14:04:58 because the clock runs slow would land in 14:00 instead
  of 14:05. Rounding matches the intent of a charger that tries to report on the boundary.
- **Store local time / `TIMESTAMP` with session TZ.** MySQL `TIMESTAMP` converts implicitly and breaks after
  2038. `DATETIME` holding UTC by convention is explicit.
- **Default time zone Europe/Brussels for offset-less queries.** Convenient for local users, but hides the
  ambiguity. It's a front-end concern.
