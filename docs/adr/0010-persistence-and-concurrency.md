# 0010. Persistence: plain JDBC, init-script schema, per-charger locking

- **Status:** Accepted
- **Date:** 2026-11-26

## Context

- MySQL is mandated. `docker compose up` from a fresh clone must work with no manual steps.
- Ingest has to be atomic (ADR 0004) and idempotent (ADR 0002), and plausibility checks read neighbouring
  intervals (ADR 0005). Two concurrent pushes from the same charger (e.g. a retry racing a slow original) must
  not both classify the same key as `CREATED`, and must not check plausibility against data the other is
  about to change.

## Decision

**Engine and schema**
- MySQL 8.4 LTS, InnoDB, `utf8mb4`. Ingest transactions run at **`READ COMMITTED`** (see below). The pool's
  default is also `READ COMMITTED` (`hikari.transactionIsolation`), so reads run at it too; each read is a single
  autocommit statement, so this sees the same data as `REPEATABLE READ` would.
- Schema in `db/init/001-schema.sql`, run by the MySQL image's `docker-entrypoint-initdb.d` on first start.
  No seed data: chargers register themselves with their first push (ADR 0013).
- Tables: `charger`, `ingest_batch`, `sample_revision` (ADR 0001, 0002), with foreign keys.
- **Charger ids are case-sensitive ASCII** (`ascii_bin`). With the default `utf8mb4_0900_ai_ci` collation,
  `Charger-001` and `charger-001` would be the same primary key, and the API would silently merge two
  devices. The REST layer also restricts ids to `^[A-Za-z0-9._-]{1,64}$` (`400` on ingest, `404` on reads),
  so an over-long id can't reach the database as a truncation error (`500`).

```sql
CREATE TABLE charger (
  id                     VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
  rated_power_w          INT         NULL,   -- last valid reported rating (ADR 0013)
  rated_power_changed_at DATETIME(6) NULL,
  firmware_version       VARCHAR(64) NULL,
  max_source_seq         BIGINT      NULL,   -- highest sequence seen (ADR 0002)
  max_seq_interval       DATETIME    NULL,   -- interval that sequence was emitted for
  created_at             DATETIME(6) NOT NULL,
  last_push_at           DATETIME(6) NULL    -- recorded_at of the last committed batch (ADR 0006)
);
```

**Access:** plain JDBC with `PreparedStatement`s in `telemetry-store-mysql`. Batch inserts use
`addBatch`/`executeBatch` with `rewriteBatchedStatements=true`.

**Concurrency: serialise ingest per charger, parallel across chargers.** Each ingest transaction starts with:

```sql
-- connection.setTransactionIsolation(TRANSACTION_READ_COMMITTED); setAutoCommit(false)
--   (the store restores both before the connection goes back to the pool; the pool default is already
--   READ COMMITTED and the driver tracks session state locally (useLocalSessionState), so the isolation
--   calls cost no round trip; only SET autocommit=0 and =1 reach the server; see perf/REPORT.md)
-- innodb_lock_wait_timeout = 5 for all pooled connections: JDBC URL
--   sessionVariables=innodb_lock_wait_timeout=5
INSERT INTO charger (id, created_at)
VALUES (?, UTC_TIMESTAMP(6)) ON DUPLICATE KEY UPDATE id = id;  -- register on first push, no rating yet
SELECT rated_power_w, max_source_seq, max_seq_interval, last_push_at,
       GREATEST(UTC_TIMESTAMP(6), COALESCE(last_push_at + INTERVAL 1 MICROSECOND, UTC_TIMESTAMP(6)))
         AS recorded_at                                        -- ADR 0006
FROM charger WHERE id = ? FOR UPDATE;                          -- row lock = per-charger mutex
```

Then, in this order: read existing keys and the neighbouring belief, let core classify and decide the
effective rating (ADR 0013), insert `ingest_batch` (its id is needed by the revisions), batch-insert the
`CREATED` revisions, update the charger row (`last_push_at`, `max_source_seq`, rating if changed), commit. The
lock is released at commit.

**Why `READ COMMITTED` for ingest.** Under `REPEATABLE READ`, InnoDB fixes the read snapshot at the first
plain `SELECT` of the transaction. If any non-locking read ever ran *before* the `FOR UPDATE` (a later
refactor, a logging query), the classification would use a snapshot from before the previous holder of the
lock committed, miss its keys, and the insert would hit the unique key: a `500` instead of `DUPLICATE`.
`READ COMMITTED` gives every statement a fresh snapshot, so whatever runs after the lock sees everything
committed before it. It also takes fewer gap locks on `sample_revision`, so fewer cross-charger deadlocks.

**Timeouts and retries.**
- The charger lock is held for one short transaction. A second push for the same charger waits at most
  `innodb_lock_wait_timeout = 5 s`. On a lock-wait timeout (1205) the store does **not** retry: it answers
  `503` with `Retry-After`, because another push for this charger is still running and the charger's own
  retry will sort it out. Retrying on the server would hold a pooled connection for up to 3 × 5 s, and a
  single charger firing parallel retries could drain the pool for everyone.
- On a deadlock (1213) the store retries the whole transaction up to 3 times. The unit of work handed in by
  core must therefore be **re-runnable**: it re-reads its snapshot, gets a fresh `recorded_at`, and has no
  side effects outside the transaction. Per-batch logging and metrics happen after commit.
- JDBC `queryTimeout` 5 s per statement. Together with the lock wait this bounds a transaction at roughly
  10 s, which is the settle window for `asOf` (ADR 0006).

**Database unavailable at startup or later.** The pax-jdbc HikariCP pool is configured with
`initializationFailTimeout = -1`, so the `DataSource` service registers even if MySQL isn't reachable yet.
With the default, a slow MySQL start makes pool creation fail, the `DataSource` never appears, the store
components never activate, and the backend serves `404`/`500` until it is restarted. Connection failures at
request time surface as `TelemetryUnavailableException` → `503` (ADR 0009, 0011).

The MySQL healthcheck must use TCP (`mysqladmin ping -h 127.0.0.1`), not the default socket. During
first-start initialisation the image runs a temporary server with networking disabled, and a socket ping
would report "healthy" before `db/init/*.sql` has run.

**Reads** don't take locks (consistent snapshot reads). Rows are never updated, so an as-of query can only
change by *new* rows appearing with `recorded_at <= asOf`, which stops after the settle window.

## Consequences

- Classification and plausibility checks see a stable picture of that charger's data, with no
  check-then-insert races. The unique key is still the last line of defence.
- Throughput per charger is serialised, but one charger pushes every 5 minutes, so contention is
  practically zero. Different chargers don't block each other (rare gap-lock deadlocks between neighbouring
  key ranges are retried).
- Read endpoints share the pool with ingest. A burst of heavy reads (31-day energy queries) can delay
  ingest; at scale, reads go to a replica or a separate pool.
- Init scripts only run on an **empty** data volume. Schema changes during development need
  `docker compose down -v`. A real deployment needs a migration tool (Flyway/Liquibase) instead (deferred).
- No ORM means hand-written SQL, but it's a handful of statements and they stay readable in review.

## Alternatives considered

- **Flyway inside the OSGi runtime.** The proper long-term answer, but Flyway's classpath scanning in OSGi
  costs setup time for no benefit to the case.
- **`SERIALIZABLE` isolation.** Turns every read into a shared lock and causes more deadlocks. An explicit
  row lock on the charger is narrower and easier to reason about.
- **`REPEATABLE READ` for ingest (MySQL default).** Correct only as long as nothing reads before the lock.
  That is an invariant nobody sees in the code. `READ COMMITTED` removes it.
- **Application clock for `recorded_at`.** Breaks precedence when replicas' clocks disagree (ADR 0006).
- **Optimistic: rely only on the unique key and catch duplicate-key errors.** Handles idempotency, but not the
  read-neighbours-then-flag step.
- **`INSERT IGNORE`.** Also swallows unrelated errors (truncation, FK), which goes against "don't poison the
  dataset".
