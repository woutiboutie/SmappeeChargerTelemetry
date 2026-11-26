# 0001. Bitemporal, append-only revision model

- **Status:** Accepted
- **Date:** 2026-11-26

## Context

A charger pushes one meter sample per 5-minute interval. The same `(charger, interval)` can be reported
more than once:

- replayed after a connectivity loss (identical content, possibly out of order);
- corrected later (clock resync, provisional value superseded, manual correction after a meter swap).

The case asks for two kinds of question:

1. *"What is the latest reading for charger X today at 14:00?"* — current belief about an interval.
2. *"What did we believe that interval's reading was as of yesterday?"* — belief at a past point in time.

That needs two independent time axes:

| Axis             | Meaning                                        | Column           |
|------------------|------------------------------------------------|------------------|
| Event time       | The 5-minute interval the measurement describes | `interval_start` |
| Transaction time | When the backend durably recorded that value    | `recorded_at`    |

## Decision

Store every distinct reported value as an **immutable row** in `sample_revision`. Rows are never updated or
deleted by the application.

```sql
CREATE TABLE sample_revision (
  id             BIGINT AUTO_INCREMENT PRIMARY KEY,
  charger_id     VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,  -- case-sensitive (ADR 0010)
  interval_start DATETIME     NOT NULL,   -- event time, UTC, aligned to 5 min (ADR 0006)
  source_seq     BIGINT       NOT NULL,   -- charger-assigned sequence (ADR 0002)
  energy_wh      BIGINT       NULL,       -- cumulative active-energy register
  temperature_c  DECIMAL(6,2) NULL,       -- must hold the whole Tier-1 range up to 1000 °C (ADR 0005)
  rated_power_w  INT          NULL,       -- effective rating for this push (ADR 0013)
  reported_at    DATETIME(3)  NOT NULL,   -- raw timestamp from the charger, before snapping
  recorded_at    DATETIME(6)  NOT NULL,   -- transaction time, one value per batch (ADR 0006)
  batch_id       BIGINT       NOT NULL,
  quality_flags  SET(...)     NOT NULL DEFAULT '',   -- ADR 0005
  UNIQUE KEY uq_sample_identity (charger_id, interval_start, source_seq),
  KEY ix_belief   (charger_id, interval_start, recorded_at, source_seq),
  KEY ix_recorded (charger_id, recorded_at),
  CONSTRAINT fk_revision_charger FOREIGN KEY (charger_id) REFERENCES charger (id),
  CONSTRAINT fk_revision_batch   FOREIGN KEY (batch_id)   REFERENCES ingest_batch (id)
);
```

The `ingest_batch` row is inserted first (its id is needed here); its counters are known before any insert,
because classification happens in memory (ADR 0002).

Every question is answered by one rule: **the belief about `(charger, interval)` as of time `T` is the revision
with the greatest `(recorded_at, source_seq)` where `recorded_at <= T`** (precedence: ADR 0003).
"Now" is just `T = now`.

```sql
SELECT * FROM (
  SELECT r.*,
         ROW_NUMBER() OVER (PARTITION BY r.interval_start
                            ORDER BY r.recorded_at DESC, r.source_seq DESC) AS rn
  FROM sample_revision r
  WHERE r.charger_id = :charger
    AND r.interval_start BETWEEN :from AND :to
    AND r.recorded_at   <= :asOf
) belief
WHERE rn = 1
ORDER BY interval_start;
```

The revision history of one interval is all its rows ordered by `recorded_at`.

A revision replaces the **whole sample**. If a correction omits temperature, the believed temperature for
that interval becomes `null`. Fields are not merged across revisions.

## Consequences

- "As of yesterday" queries are exact and cheap. No reconstruction from logs. They are **reproducible once
  `asOf` is older than the settle window** (the longest an ingest transaction can stay open, ADR 0006/0010):
  a transaction stamps `recorded_at` before it commits, so for a few seconds an in-flight batch can still
  appear "in the past". `asOf` values in the future are rejected for the same reason (ADR 0011).
- Audit trail for free: you can always explain why a number changed and when.
- Ingestion is insert-only, which keeps transactions short and avoids update contention.
- "Current" queries need a window function rather than a plain lookup. Fine at case scale with
  `ix_belief`. At thousands of chargers, add a `current_sample` projection maintained in the same
  transaction (see [architecture](../architecture.md#scaling)).
- Storage grows with every correction. Corrections are rare compared to new samples, so this is acceptable.
- Rows are never deleted, so retention/GDPR erasure needs an explicit, out-of-band job (out of scope).
- `quality_flags` is a MySQL `SET`, so adding a flag is an `ALTER TABLE`. Acceptable while the flag list is
  part of the spec; a `BIGINT` bitmask would avoid the DDL if flags start changing often.

## Alternatives considered

- **Upsert one row per interval (`ON DUPLICATE KEY UPDATE`).** Simplest, but destroys history and cannot
  answer "as of yesterday". Rejected: fails a core requirement.
- **SCD type 2 (`valid_from`/`valid_to` on transaction time).** Fast current lookups (`valid_to IS NULL`) but
  every correction updates the previous row. Out-of-order and same-batch revisions make the update logic
  fiddly. You get the same answers by deriving `valid_to` from the next row's `recorded_at`. Kept as a
  possible optimisation, not the source of truth.
- **Full event sourcing with a separate projection store.** Overkill for one fact type in a 3-hour timebox.
