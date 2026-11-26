# 0008. Definition of "latest reading"

- **Status:** Accepted
- **Date:** 2026-11-26

## Context

"Latest reading for a charger" can mean the newest *interval* we hold, or the reading from the newest
*push* we received. These differ during backfill and after late corrections.

*Clarification:* the latest reading is **the last point in time we received a push**.

## Decision

`GET /api/v1/chargers/{id}/readings/latest` returns the revision with the greatest
`(recorded_at, interval_start, source_seq)`:

```sql
SELECT … FROM sample_revision WHERE charger_id = ?
ORDER BY recorded_at DESC, interval_start DESC, source_seq DESC LIMIT 1;   -- uses ix_recorded
```

That is: from the most recent push **that stored something**, the newest interval it contained. The value is
that interval's **current belief**: no revision has a later `recorded_at`, and within the batch the highest
`source_seq` for that interval is picked, which is exactly the precedence rule (ADR 0003).

A push consisting only of `DUPLICATE`s or `CONFLICT`s stores no revision, so it doesn't move "latest". It
does move `lastPushAt`. That's deliberate: a replay of old data says the charger is alive, not that it has a
new reading. The response shows both, so the difference is visible.

The response always includes both time axes, so the caller can see what they got:

```json
{
  "chargerId": "charger-001",
  "lastPushAt": "2026-11-26T14:00:03.218114Z",
  "reading": {
    "intervalStart": "2026-11-26T14:00:00Z",
    "energyWh": 1564630,
    "temperatureC": 31.5,
    "sourceSequence": 18234,
    "recordedAt": "2026-11-26T14:00:03.218114Z",
    "flags": [],
    "revisionCount": 1
  }
}
```

The reading is wrapped (ADR 0011), so "known charger, no reading" is `"reading": null` in
the same shape. That only happens for a charger whose every push so far was `DUPLICATE`/`CONFLICT`, which
can't happen on a first push, so in practice it's a defensive case.

`GET /api/v1/chargers` also lists `lastPushAt` per charger, so silent chargers are easy to spot.

`404` if the charger is unknown.

## Consequences

- Matches the operational question "what did this charger last tell us?". It's also the signal for "is this
  charger alive?".
- After an outage, the reconnect batch contains the buffer *and* the current interval, so the latest push
  normally also holds the newest interval. The edge case: a charger re-pushes only an old correction. Then
  "latest" is that old interval, by definition. The newest interval by event time is
  `GET …/readings?from=…&to=…`.

## Alternatives considered

- **Newest `interval_start`.** The more "physical" reading, but not what Smappee asked for. Still available
  through the range endpoint.
