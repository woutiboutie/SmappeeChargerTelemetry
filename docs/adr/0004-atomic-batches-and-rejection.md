# 0004. Atomic batches and all-or-nothing rejection

- **Status:** Accepted
- **Date:** 2026-11-26

## Context

The case: *"A pushed batch lands fully or not at all."* After an outage a charger replays its buffer as one
or more batches. If one sample in a batch is unusable, we have to decide what happens to the rest, and what
the charger should do about it.

*Clarification:* the choice is ours. Smappee wants the reasoning.

Important input from ADR 0005: we **reject** only data that is structurally unusable. Implausible data is
stored and flagged. So rejections are rare and always mean "this sample can never be stored as sent".

## Decision

**One push = one charger = one database transaction.** The endpoint is
`POST /api/v1/chargers/{chargerId}/samples` with body `{"samples": [...]}` (contract in ADR 0012; a normal
5-minute push is a batch of one). The `ingest_batch` row, all `CREATED` revisions and the charger's `last_push_at` commit together or not
at all.

**Response contract:**

| Status | When | Body | Charger action |
|---|---|---|---|
| `200 OK` | Batch committed (even if every sample was `DUPLICATE`) | Summary + per-sample `outcome` and `flags` | Drop batch from buffer |
| `400 Bad Request` | The **request** is unusable: unparseable JSON, body not an object, `samples` missing / not an array / empty, invalid `chargerId` in the path | `application/problem+json` | Don't retry (a resend is byte-identical). Move the batch to the dead-letter file |
| `413 Content Too Large` | More than `maxBatchSize` samples (default 500) or more than `maxBodyBytes` (default 1 MiB) | problem | Split batch and resend |
| `415 Unsupported Media Type` | Not `application/json` | problem | Bug. Move to dead-letter |
| `422 Unprocessable Content` | Request is well-formed, but ≥1 **sample** is unusable: a field missing or of the wrong type, or a hard rule violated (ADR 0005) | problem + `errors[]` with `index`, `field`, `code`, `message` for **every** failing sample | Remove the listed samples (dead-letter), resend the rest |
| `500` / `503` / timeout / connection error | Our fault or unavailable | problem (no stack trace); `503` carries `Retry-After` | Keep batch, retry with backoff; isolate a batch that keeps failing with `500` (ADR 0012) |

**The 400/422 line is drawn at the sample.** Anything wrong *inside one sample* (missing `timestamp`,
`"energyWh": "abc"`, a fractional `sequence`) is a `422` that names that index, so the charger drops one
sample and keeps the rest. If per-sample type errors were a `400`, one bad field would make the charger
discard every good sample in the batch, which after an outage can be hundreds. The REST layer therefore
parses the body into a JSON tree and validates each sample itself, instead of letting a data-binding
exception for one field fail the whole body.

On `422` **all** offending samples are reported at once, not just the first, so the charger needs one
round-trip to clean up, not N. The problem body also carries `serverTime`, so a charger rejected for
`FUTURE_TIMESTAMP` can see that its clock is off.

`maxBodyBytes` is checked while reading the stream (before parsing), so an oversized body can't exhaust
memory. `maxBatchSize` is a business rule and is checked in `telemetry-core`, so every ingest adapter gets it
(ADR 0009).

Every rejected request is logged with `chargerId`, request size, status and reason codes. The raw payload is
truncated and logged at DEBUG only.

## Consequences

- The database is never partially written. A crash mid-batch rolls back, and a retry is safe thanks to
  idempotency (ADR 0002).
- No good data is lost on a `422`: the valid samples are resent and land on the next attempt. Idempotency
  makes that resend harmless even if part of it was already stored by an earlier batch.
- The charger's buffer stays a simple FIFO queue with three reactions (dead-letter / dead-letter listed and
  resend / retry). It doesn't track per-sample state across responses.
- `FUTURE_TIMESTAMP` is the one hard rule that depends on *when* you ask: a charger whose clock runs more
  than 5 minutes fast gets every sample dead-lettered. The samples aren't lost (the dead-letter file keeps
  them and they can be replayed after a clock fix) and `serverTime` in the response makes the cause obvious,
  but nothing replays them automatically.
- One bad sample costs the whole batch an extra round-trip. That's acceptable because hard rejections
  should be very rare (ADR 0005).
- Rejected payloads are only in logs, not in the database. A `rejected_push` table for forensics would be a
  cheap addition. Deferred.

## Alternatives considered

- **Partial acceptance (`207 Multi-Status`).** Store the valid samples, report the invalid ones. Friendlier
  for throughput, but breaks the explicit "fully or not at all" requirement and makes "did my batch land?"
  a per-sample question for the charger.
- **Reject only with the first error.** Simpler server side, but a batch with k bad samples needs k
  round-trips.
- **`409 Conflict` for semantic errors.** `409` is about resource state. `422` says "your content is
  invalid", which is the case here.
