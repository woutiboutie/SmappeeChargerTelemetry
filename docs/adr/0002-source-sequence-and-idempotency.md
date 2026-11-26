# 0002. Source sequence and idempotent ingestion

- **Status:** Accepted
- **Date:** 2026-11-26

## Context

The case requires idempotency: *"a charger replaying the same samples (same charger, interval, source
sequence) must not create duplicates or corrupt data."*

*Clarification:* Example: a charger pushed 15:00, 15:05 and 15:10, went offline for 4 hours, and on
reconnect accidentally replays 83 samples instead of 80, including the three it already delivered. Those
three must **not** overwrite existing values, and we must be able to **show** that the duplicates
arrived.

The case leaves "source sequence" undefined, so we define it as part of the push contract.

## Decision

**Definition.** `sequence` is a per-charger, monotonically increasing counter. The charger persists it and
increments it once for every sample it *emits*, whether that is a new interval or a correction of an old one.
A replay re-sends the stored sample unchanged, with its original `sequence`.

- `(charger, interval, sequence)` identifies one **emission** → it is the idempotency key.
- A correction for an interval has the same `(charger, interval)` and a new, higher `sequence` → it is a new
  revision (ADR 0001).

**Ingestion outcomes** (per sample, inside the batch transaction):

| Situation | Outcome | Stored? |
|---|---|---|
| Key not seen before | `CREATED` | Yes, new revision |
| Key exists, same `energyWh` and `temperatureC` | `DUPLICATE` | No |
| Key exists, different values | `CONFLICT` | No. First write wins, logged at WARN |

"Key exists" means: in the database **or earlier in the same batch**. A charger that puts the same emission
twice into one request gets `CREATED` + `DUPLICATE`, not a unique-key violation. Without this, the second
insert would fail the whole transaction with a `500`, and because a retry is byte-identical the batch would
fail forever and block the charger's FIFO (ADR 0012).

Values are compared **after normalising to storage precision**: `temperatureC` rounded half-up to 2 decimals
(the column is `DECIMAL(6,2)`), `energyWh` as an integer. Otherwise a replay of `31.456` would be compared
with the stored `31.46` and wrongly reported as `CONFLICT`.

`CONFLICT` means the charger broke the protocol (same emission, different content). We don't fail the batch
for it: the stored value is safe and the charger can't fix it by retrying. We surface it.

**Proof that duplicates arrived.** Every push creates an `ingest_batch` row in the same transaction:

```sql
CREATE TABLE ingest_batch (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY,
  charger_id      VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  received_at     DATETIME(6) NOT NULL,   -- equals recorded_at of its revisions
  sample_count    INT NOT NULL,
  created_count   INT NOT NULL,
  duplicate_count INT NOT NULL,
  conflict_count  INT NOT NULL,
  flagged_count   INT NOT NULL,
  KEY ix_batch_charger (charger_id, received_at),   -- GET …/ingest-batches, newest first
  CONSTRAINT fk_batch_charger FOREIGN KEY (charger_id) REFERENCES charger (id)
);
```

The duplicates also show up in the push response (per-sample `outcome`), in a structured log line per batch,
and through `GET /api/v1/chargers/{id}/ingest-batches`. In the 83-sample example the batch reads
`created=80, duplicate=3`.

**Mechanics.** In the transaction: lock the charger row (ADR 0010), load existing keys for the batch's
intervals in one query, classify each sample in batch order (adding each `CREATED` key to the in-memory key
set), insert the `CREATED` ones. The unique constraint `uq_sample_identity` is the safety net if the
classification is ever wrong. If it fires, that is a bug in the classifier: the request fails with `500` and
the charger's poison-batch handling isolates the sample (ADR 0012).

## Consequences

- Retrying a whole batch after a timeout is always safe. The charger never has to know whether the first
  attempt landed. This is what makes the simple retry policy in ADR 0012 correct.
- Replays can never override a correction, because a replayed key is a `DUPLICATE` and is not inserted.
- Duplicates are counted, not stored row-by-row. We can prove *how many* arrived per batch, not their exact
  payloads. A per-sample `sample_receipt` table would give a full arrival log. Deferred: more rows than it
  is worth at case scope.
- If a charger loses its counter (factory reset) and restarts at 0, its new emissions are for *new*
  intervals, so their keys don't collide and they are stored as `CREATED`. Only a reused
  `(interval, sequence)` pair would show up as `CONFLICT`, which is rare. To make a reset visible anyway, the
  `charger` row keeps `max_source_seq` and the `max_seq_interval` it was emitted for (updated under the
  charger lock, ADR 0010). A `CREATED` revision whose sequence is **lower** than `max_source_seq` while its
  interval is **later** than `max_seq_interval` gets `SEQUENCE_RESET` (ADR 0005): delivery reordering can't
  explain a newer interval carrying an older sequence. A charger that sends its live sample before its
  backlog (older intervals, lower sequences) is not flagged. A boot epoch in the key would make resets
  explicit (not built).

## Alternatives considered

- **Content hash as idempotency key.** Can't tell "replay" from "correction that happens to have the same
  value". Also ignores the sequence the case explicitly names.
- **Client-generated batch id (Idempotency-Key header).** Deduplicates whole requests only. A replay that
  regroups samples into different batches (the 83-vs-80 case) would slip through.
- **Fail the batch on `CONFLICT` (409).** The charger can't resolve it, so it would retry forever or drop
  good samples in the same batch.
