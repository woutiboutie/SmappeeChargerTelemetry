# Stress test report: baseline and quick wins

26 November 2026. How to run the test and what each stage does: [README.md](README.md).

## Summary

The baseline sustained about 2 300–2 550 single-sample pushes per second and 3 600 reads per second on one laptop,
with zero errors in every stage. Ingest was limited by two things: a per-push lookup that read the charger's
**whole history** (so pushes slowed down as a charger aged), and the 10-connection pool. Three small changes, none
touching the API, the schema or the core logic, raise ingest throughput by 26–63 % and cut its p99 latency by
15–42 %. Read throughput is unchanged; reads are bound by MySQL fetching rows, which needs a bigger change.

| Stage | Baseline req/s | Final req/s | Δ | p99 baseline → final |
|---|---:|---:|---:|---|
| Ingest, 16 chargers, 1 sample/push | 2 329 | 3 581 | **+54 %** | 12.2 → 8.6 ms |
| Ingest, 64 chargers, 1 sample/push | 2 547 | 4 149 | **+63 %** | 60.1 → 34.7 ms |
| Backlog replay, 16 chargers, 100 samples/push | 904 (90 k samples/s) | 1 135 (113 k samples/s) | **+26 %** | 34.4 → 29.3 ms |
| Read mix, 16 users | 3 588 | 3 581 | 0 % | unchanged |
| Read mix, 64 users | 3 613 | 3 703 | +3 % (noise) | lower for light reads, see below |
| Mixed: 32 ingest + 32 read users | 2 956 | 4 289 | **+45 %** | pushes 62.7 → 38.7 ms, reads −29 to −48 % |

Errors: none, in any run or stage. Full tables: [baseline](results/baseline.md), [final](results/after-pool20.md),
[comparison](results/comparison-baseline-vs-final.md).

## Setup

- MacBook (18 cores), Podman VM with 9 vCPU and 8 GiB. MySQL 8.4 and the Felix backend in containers in the VM,
  built from the working tree by [run.sh](run.sh); the load generator ([StressTest.java](StressTest.java)) on the
  host. A fresh, empty database for every run.
- Seed: 40 chargers × 7 days (80 640 samples plus ~5 % corrections). Then six stages of 30 s each after a 5 s warm-up,
  closed loop: every virtual user sends its next request as soon as the previous one answers.
- CPU per container is averaged over each stage's measurement window (100 % = one core).

**Noise.** The baseline was run twice. Between the two runs, ingest stages differed by 3–5 % and read stages by up to
9 %. Only differences clearly above that are counted as an effect. All comparisons below use the second baseline run
([baseline.md](results/baseline.md)), the one with CPU figures; the first is kept as
[baseline-run1.md](results/baseline-run1.md).

## Baseline: what limits throughput

### 1. Every push scans the charger's whole history (main finding)

MySQL's statement statistics (`performance_schema.events_statements_summary_by_digest`) during the ingest stages:

| Statement | Calls | Avg | Rows examined per call |
|---|---:|---:|---:|
| `COMMIT` | 96 256 | 1.70 ms | 0 |
| `SELECT DISTINCT interval_start … WHERE charger_id = ? AND interval_start < ? ORDER BY interval_start DESC LIMIT 32` | 96 295 | 0.59 ms | **1 953** |
| belief window over 32 intervals (`ROW_NUMBER() OVER …`) | 96 230 | 0.49 ms | 32 |
| 2× `SET autocommit`, 2× `SET … ISOLATION LEVEL`, `SELECT @@transaction_isolation`, `SELECT @@transaction_read_only` | ~96 000 each | 0.03–0.05 ms | |

The `DISTINCT` query is the plausibility check's "nearest earlier interval with energy" (ADR 0005). It runs on every
push. `EXPLAIN ANALYZE` on a charger with 4 788 revisions:

```
-> Limit: 32 row(s)                                    (actual time=1.83 rows=32)
  -> Sort: interval_start DESC, limit input to 32 row(s) per chunk
    -> Table scan on <temporary>                        (rows=4787)
      -> Temporary table with deduplication             (rows=4787)
        -> Covering index lookup on sample_revision using ix_latest (charger_id=…)  (rows=4788)
```

`DISTINCT` makes MySQL deduplicate the charger's **entire history** in a temporary table before it applies the
`LIMIT`. The cost grows linearly with the charger's age: at one push per 5 minutes, a charger has 105 000 intervals
after one year. Dropping `DISTINCT` alone does not fix it: on this fast-growing table the optimizer's row estimates
were stale, and it still picked `ix_latest` and sorted the whole history. With the index pinned:

```
-> Limit: 64 row(s)                                    (actual time=0.032 rows=64)
  -> Covering index range scan on sample_revision using ix_belief (reverse)
```

That is 0.03 ms instead of 1.8 ms, and it stays flat as the history grows.

### 2. Session-state round trips on every push

Each ingest transaction calls `getTransactionIsolation`, `setTransactionIsolation(READ_COMMITTED)`,
`setAutoCommit(false)`, and restores both afterwards (ADR 0010). Connector/J sends each of those to the server, and
a `transaction_read_only` check runs as well. That makes six extra round trips per push, about 0.2 ms of database
time and more on the wire. Change 2 removes the isolation query and both isolation `SET`s (the driver answers from its
local copy, and the pool already hands out READ COMMITTED connections); the two `SET autocommit` statements remain,
because autocommit really changes.

### 3. Pool size

With 16 or 64 concurrent pushers and 10 connections, most of the c=64 latency was waiting for a connection: p50 went
from 6.7 ms (c=16) to 24.6 ms (c=64) for only +9 % throughput, while MySQL used 4.4 of 9 cores and the backend 1.6.
Neither was CPU-bound.

### 4. Reads: bound by row fetches (not a quick win)

The read stages run MySQL at 6+ cores. The dominant read statement is the belief window query (series and energy).
For a 7-day energy range it examines ~2 100 revisions, and `EXPLAIN ANALYZE` shows that ~6–7 ms of its ~8–10 ms
is the range scan fetching full rows from the clustered index. The window function and sort take ~1 ms, and the
choice between `ix_belief` and `ix_latest` makes little difference. Selecting fewer columns does not help either,
because `energy_wh` and the other value columns are not in any secondary index.

## Changes

| # | Change | Where | Risk |
|---|---|---|---|
| 1 | Nearest-interval search: no `DISTINCT` (deduplicate in Java; one interval's revisions are adjacent in index order), `FORCE INDEX (ix_belief)`, first page of 4 index entries instead of 32 (usually the adjacent interval has energy) | [Queries.java](../telemetry-store-mysql/src/main/java/telemetry/store/mysql/Queries.java) | Same results. The existing multi-page IT passes, plus a new IT where a 32-entry page is cut inside an interval with 40 revisions whose belief has no energy, in both directions. A review compared old and new paging on 3 000 random histories: identical |
| 2 | `useLocalSessionState=true` on the JDBC URL; `hikari.transactionIsolation=TRANSACTION_READ_COMMITTED` | [telemetry-config.json](../telemetry-app/src/main/resources/OSGI-INF/configurator/telemetry-config.json) | Reads now also run at READ COMMITTED. Every read is a single autocommit statement, so they see the same data. The ingest transaction is unchanged. An IT checks on the server that the unit of work still runs at READ COMMITTED with autocommit off under these settings |
| 3 | `hikari.maximumPoolSize` 10 → 20 | same file | 20 connections per backend replica; MySQL's default `max_connections` (151) leaves room for 7 replicas. Under a pure heavy-read load, more heavy queries run at once (see below) |

`mvn -B verify` passes, including the MySQL integration tests. Those use the driver directly, not the runtime pool, so the pool settings themselves were exercised by the stress runs (0 errors in every stage).

## Results

### Changes 1 + 2 (pool still 10)

[results/after.md](results/after.md), [comparison](results/comparison-baseline-vs-after.md)

| Stage | Baseline | After 1+2 | Δ | MySQL CPU per push |
|---|---:|---:|---:|---|
| Ingest c=16 | 2 329 | 2 926 | +26 % | 1.94 → 1.19 ms (−39 %) |
| Ingest c=64 | 2 547 | 3 183 | +25 % | 1.72 → 1.11 ms (−35 %) |
| Backlog ×100 | 904 | 1 109 | +23 % | |
| Read mix c=16 / c=64 | 3 588 / 3 613 | 3 430 / 3 535 | −4 % / −2 % (noise) | |
| Mixed | 2 956 | 3 281 | +11 % | |

Push latency dropped at every percentile (c=16 p50 6.7 → 5.3 ms, p99 12.2 → 10.4 ms). Reads are within the noise band.

### Change 3 on top (final configuration)

[results/after-pool20.md](results/after-pool20.md), [comparison](results/comparison-baseline-vs-final.md)

With the cheaper pushes, the pool became the limit. Doubling it gave another +22 % (c=16) and +30 % (c=64) on ingest,
and +31 % in the mixed stage. MySQL CPU per push fell further to 1.04 ms. In the mixed stage, read latencies dropped
by 29–48 % at p95 and p99, because reads no longer queue behind pushes for a connection.

**Trade-off.** In the read-only c=64 stage, the light reads (latest, reading, history, batches) improved at p95/p99 by
17–23 %, but the heavy 7-day energy query got slower at p50 (22 → 33 ms; p99 64 → 67 ms): twice as many heavy queries
now share MySQL's CPU at once. Total read throughput is unchanged, because MySQL CPU is the limit there. ADR 0010
already anticipates this (heavy reads should move to a replica or their own pool at scale).

### In context

Architecture §8 estimates ~17 pushes/s on average and ~85/s at the 5-minute boundary peak for 5 000 chargers. The
baseline already handled more than 25× that peak on a laptop. The main value of change 1 is not peak throughput but that push
cost **no longer grows with each charger's history**. The baseline query would have scanned ~105 000 index entries per
push after a year of data.

## Not done: next candidates

| Candidate | Expected effect | Why not now |
|---|---|---|
| `COMMIT` is the single largest cost (1.7 ms avg, redo log plus binlog fsync per transaction) | Running MySQL with `--disable-log-bin` would remove one fsync per commit | Gives up point-in-time recovery and replication; a deployment decision, not a code fix |
| Covering index for belief reads (`ix_belief` + value columns), or daily energy rollups (architecture §8) | Removes most of the 6–7 ms of row fetches in series and energy queries | Schema change: bigger index, slower inserts, `down -v` without migrations (ADR 0010). Measure insert cost first |
| Every read also runs `SELECT … FROM charger WHERE id = ?` to return 404 for unknown chargers (120 k calls during the read stages) | One round trip per read (~0.1 ms) | Small. Would need a cache with invalidation or a joined query |
| Separate pool, or replica, for heavy reads | Isolates ingest from 31-day energy queries | Already in ADR 0010 as the scale step |

## Reproduce

```sh
perf/run.sh baseline        # on the commit before the changes
perf/run.sh after-pool20    # on this branch
java perf/StressTest.java compare perf/results/baseline.tsv perf/results/after-pool20.tsv
```
