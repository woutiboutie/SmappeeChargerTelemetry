# Architecture review — 2026-11-26

An adversarial pass (with Claude Code) over `architecture.md` and ADRs 0001–0013, before any code was
written. The goal was to find places where the design would produce a `500`, lose data, return a wrong number
or contradict itself. The fixes are folded into the ADRs. This file records what was found and why it
mattered.

## Would have broken in production

| # | Finding | Effect if built as written | Fix | ADR |
|---|---|---|---|---|
| 1 | The same emission twice **in one batch** was classified against the database only | Both copies `CREATED` → unique-key violation → `500`. The retry is byte-identical, so the batch fails forever and blocks the charger's FIFO | Classify against DB keys ∪ keys seen earlier in the batch | 0002 |
| 2 | `temperature_c DECIMAL(5,2)` but Tier-1 accepts up to 1000 °C | 999.99 < t ≤ 1000 passes validation and fails the insert → `500` | `DECIMAL(6,2)` | 0001 |
| 3 | `DUPLICATE` vs `CONFLICT` compared raw input with rounded stored values | Replay of `31.456` vs stored `31.46` → spurious `CONFLICT` | Compare after normalising to storage precision | 0002 |
| 4 | Missing/wrong-typed sample fields were a `400` | Charger dead-letters the **whole** batch (up to 500 good samples after an outage) for one bad field | 400 = request unusable, 422 = per-sample (with index). Parse to a JSON tree, validate per sample | 0004, 0005 |
| 5 | `recorded_at` taken "when the transaction starts", from the app clock | A push that waited on the charger lock gets the *earlier* timestamp although it was processed later; replicas with clock skew reorder revisions. "Most recent wins" picks the wrong value | Stamp after the lock, from the DB clock, monotonic per charger | 0003, 0006, 0010 |
| 6 | "As-of queries are stable by construction" | Not true: a batch stamped before commit appears "in the past" after it commits | Documented settle window (~10 s, bounded by timeouts); future `asOf` → `400` | 0001, 0006, 0011 |
| 7 | `REPEATABLE READ` for ingest | Correct only if no plain `SELECT` ever runs before `FOR UPDATE`; otherwise a stale snapshot → missed keys → `500` | `READ COMMITTED` for ingest transactions | 0010 |
| 8 | Lock-wait timeouts retried 3× on the server, default 50 s wait | One charger with parallel retries can hold pooled connections for minutes and starve all others | 5 s lock wait, `503` + `Retry-After` on timeout, retry only deadlocks | 0010 |
| 9 | HikariCP default `initializationFailTimeout`; MySQL socket healthcheck | MySQL slow to start → `DataSource` never registers → backend dead until restart. Socket ping is "healthy" during init scripts | Lazy pool start; TCP healthcheck | 0010, arch |
| 10 | Energy: pairwise deltas | A single low reading (or a trusted correction that doesn't fit) **over-counts**; a single spike creates a phantom reset. Contradicted "never over-reports" | Baseline + one-reading look-ahead to classify outliers; over-count bound documented | 0007 |
| 11 | Simulator re-ran the 24 h backfill on every start, and didn't persist the register | `docker compose restart charger-002` (which the ADR recommends) = 288 bogus corrections + a fake meter swap | Backfill only on empty state; persist register, last interval, session state | 0012 |
| 12 | `MALFORMED` fault sent broken JSON for a buffered batch | `400` is not retryable → real samples dead-lettered | Garbage is an extra request built from a copy | 0012 |
| 13 | Unlimited retries + FIFO, no poison handling | A batch that deterministically causes `500` blocks the charger forever, then the buffer drops data | Bisect after 5 consecutive `500`s, dead-letter the single poison sample | 0012 |
| 14 | All chargers push exactly on the 5-minute boundary | "17 req/s at 5 000 chargers" is really 5 000 req/s for one second | Persisted per-charger `PUSH_OFFSET` (0–60 s) | 0012, arch |
| 15 | Default `utf8mb4_0900_ai_ci` collation on charger ids | `Charger-001` and `charger-001` are the same primary key | `ascii_bin` + id pattern | 0010, 0011 |
| 16 | No lower bound on timestamps | A charger whose RTC reset to 1970 pollutes history; year < 1000 fails `DATETIME` → `500` | `TIMESTAMP_TOO_OLD` (default 90 days) | 0005, 0006 |

## Wrong claims or contradictions

| Finding | Fix | ADR |
|---|---|---|
| "Counter reset → keys collide → `CONFLICT`, visible": new emissions are for new intervals, so they don't collide; a reset was silent | `max_source_seq` + `max_seq_interval` on the charger, `SEQUENCE_RESET` flag | 0002, 0005 |
| Worked example had a 6 000 Wh step in 5 min on a 22 kW charger (implausible), and forgot the live sample in the reconnect batch and the overnight sequences | Numbers fixed, energy line added | arch §4 |
| Energy example: after a reset to 120 Wh, the last reading was 1 564 630 Wh | Numbers fixed, arithmetic shown | 0007 |
| "A reset under-reports by at most one interval": false across a gap | Restated: up to the gap | 0007 |
| `coverage.expectedIntervals = 145` for 12 h: that's readings, not intervals | Renamed to `*Readings`, added `complete` | 0007 |
| Latest-reading query in the architecture lacked the `source_seq` tie-break; flat response vs "`reading: null`" | Query aligned, response wrapped; duplicates-only pushes explained | 0008, arch |
| First push with a rating flagged `RATED_POWER_CHANGED` (null → value); registration upsert stored an unvalidated rating | First known rating isn't a change; register without rating | 0013, 0010 |
| `maxBatchSize` "from Config Admin" in core, but checked in REST; `HealthResource` checks the DB though REST "doesn't know there is a database" | `maxBatchSize` in core (413 via api exception), `maxBodyBytes` in REST; `HealthCheck` whiteboard | 0009, arch |
| "Jakarta later is a dependency swap plus an import rename" | Aries has no Jakarta version; the whiteboard implementation changes | 0009 |
| pax-jdbc-config without pax-jdbc-mysql | Added (Connector/J registers no `DataSourceFactory`) | 0009 |
| `PT30S` "shows multiple revisions per interval" | Would re-label 14:02 readings as 14:00 and snap 14:02:30 to 14:05. Push cadence and sampling grid are now separate settings | 0012 |
| Insert order: revisions before `ingest_batch` although revisions need `batch_id` | Batch row first | 0001, 0010, arch |
| `history?limit` returned the oldest revisions | Most recent `limit`, plus `totalRevisions`/`truncated` | 0011 |
| No range cap on `energy` | 31 days, same as `readings` | 0007, 0011 |
| `+01:00` in a query string arrives as a space | Documented, explicit `400`, README examples use `Z` | 0011 |
| Partitioning by `interval_start` "for cheap retention" | MySQL needs the column in every unique key, and no FKs on partitioned tables | arch §8 |

## Still open

- **Register semantics.** Is the value labelled `T` read at `T` or at `T+5m`? We assume `T`, and the
  "describes the interval" wording leans slightly towards `T+5m`. The impact is contained (ADR 0006).
  This is a question for Smappee.
- Multi-reading dips still over-count, within a stated bound (ADR 0007).
- `FUTURE_TIMESTAMP` dead-letters everything from a charger whose clock is > 5 min fast. Recoverable from the
  dead-letter file, but not replayed automatically (ADR 0004).
