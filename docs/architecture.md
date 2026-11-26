# Architecture sketch — Charger Telemetry Explorer

This is a sketch: it shows the shape of the system and points to the [ADRs](adr/README.md) for the reasoning.
The diagrams are Mermaid and render on GitHub/GitLab.

## 1. Deployment (`docker compose up`)

```mermaid
flowchart LR
    subgraph compose["docker compose"]
        direction LR
        c1["charger-001<br/>profile: clean · 7.4 kW"]
        c2["charger-002<br/>profile: flaky · 11 kW"]
        c3["charger-003<br/>profile: garbage · 22 kW"]

        subgraph felix["backend (Apache Felix, :8080)"]
            rest["telemetry-rest<br/>JAX-RS whiteboard"]
            core["telemetry-core"]
            store["telemetry-store-mysql"]
        end

        db[("MySQL 8.4<br/>db/init/*.sql")]

        c1 & c2 & c3 -- "POST /api/v1/chargers/{id}/samples<br/>every 5 min + backlog replay" --> rest
        rest --> core --> store -- JDBC / HikariCP --> db
    end

    user(["curl / reviewer"]) -- "GET /api/v1/..." --> rest

    s1[("charger-001-state<br/>own buffer + sequence")] -.- c1
    s2[("charger-002-state<br/>own buffer + sequence")] -.- c2
    s3[("charger-003-state<br/>own buffer + sequence")] -.- c3
    v2[("mysql-data")] -.- db
```

- Each charger has its **own** named volume, standing in for the charger's on-board flash. Nothing is shared
  between chargers: one charger's backlog, sequence counter or corrupted state can't affect another
  (ADR 0012).

- `mysql` has a healthcheck over TCP (`mysqladmin ping -h 127.0.0.1`). A socket ping reports healthy while the
  image is still running `db/init/*.sql` on a temporary, network-less server (ADR 0010). `backend` waits for
  it (`depends_on: condition: service_healthy`) and exposes `/api/v1/health` for its own healthcheck. The
  connection pool also starts without a reachable database, so a slow MySQL never leaves the backend
  without a `DataSource`.
- Chargers deliberately do **not** wait for the backend. Starting early exercises their buffer and backoff
  (ADR 0012).

## 2. OSGi bundles and services

```mermaid
flowchart TB
    subgraph rest["telemetry-rest"]
        R1["SampleIngestResource"]
        R2["ChargerResource · ReadingResource<br/>EnergyResource · HealthResource"]
        RX["Jackson provider · ProblemExceptionMappers<br/>@JaxrsApplicationBase(api/v1)"]
        RCFG[/"PID telemetry.rest<br/>(maxBodyBytes)"/]
    end

    subgraph api["telemetry-api (exported)"]
        S1(["IngestService"])
        S2(["ReadingQueryService"])
        S3(["EnergyService"])
        S4(["HealthCheck"])
        M["records: Sample, Revision, Reading,<br/>EnergyReport, QualityFlag, IngestResult<br/>exceptions mapped to 413/422/404/503"]
    end

    subgraph core["telemetry-core (private)"]
        I["IngestServiceImpl"]
        Q["ReadingQueryServiceImpl"]
        E["EnergyServiceImpl"]
        P["SampleValidator · PlausibilityChecker<br/>EnergyCalculator  (pure Java)"]
        CFG[/"PID telemetry.validation<br/>(thresholds, maxBatchSize)"/]
    end

    subgraph spi["telemetry-spi (exported)"]
        SP1(["SampleStore<br/>inChargerTransaction(id, work)"])
        SP2(["ChargerRegistry"])
    end

    subgraph mysql["telemetry-store-mysql (private)"]
        J1["JdbcSampleStore"]
        J2["JdbcChargerRegistry"]
        J3["DatabaseHealthCheck"]
    end

    DS(["DataSource<br/>(dataSourceName=telemetry)<br/>pax-jdbc-mysql + HikariCP"])

    R1 --> S1
    R2 --> S2 & S3
    R2 -- "0..n" --> S4
    J3 -. provides .-> S4
    RCFG -.-> R1
    I -. provides .-> S1
    Q -. provides .-> S2
    E -. provides .-> S3
    I & Q & E --> P
    CFG -.-> I & E
    I & Q & E --> SP1 & SP2
    J1 -. provides .-> SP1
    J2 -. provides .-> SP2
    J1 & J2 & J3 --> DS
```

Dependencies point inward (`rest → api ← core → spi ← store`). All wiring is Declarative Services. Config
comes from Config Admin via the OSGi Configurator with env interpolation. REST reaches the database only
through api types: `HealthCheck` services and api exceptions. Details in ADR 0009.

## 3. Ingest flow

```mermaid
sequenceDiagram
    autonumber
    participant C as Charger
    participant R as SampleIngestResource
    participant I as IngestService (core)
    participant S as SampleStore (mysql)
    participant DB as MySQL

    C->>R: POST /chargers/{id}/samples {charger:{ratedPowerW,…}, samples:[…]}
    R->>R: content-type, chargerId pattern, body ≤ maxBodyBytes,<br/>parse to JSON tree (not data binding)
    alt bad id / not JSON / no samples array / too many bytes / wrong type
        R-->>C: 400 / 413 / 415 problem+json
    end
    R->>I: ingest(chargerId, charger, raw samples)
    I->>I: count ≤ maxBatchSize, else BatchTooLargeException → 413
    I->>I: per sample: fields + types, Tier-1 hard rules (ADR 0005)
    alt any sample unusable
        I-->>R: InvalidSamplesException(all errors)
        R-->>C: 422 problem+json errors[index, field, code], serverTime
    end
    I->>I: snap timestamps to 5-min intervals (ADR 0006)
    I->>S: inChargerTransaction(chargerId, work)
    S->>DB: BEGIN (READ COMMITTED), register charger if new,<br/>SELECT … FOR UPDATE (per-charger lock, ≤ 5 s wait)
    alt lock wait timeout
        S-->>R: TelemetryUnavailableException → 503 + Retry-After
    end
    S->>DB: recorded_at = max(DB now, last_push_at + 1 µs) (ADR 0006)
    S->>DB: load existing keys + belief around the batch
    S-->>I: snapshot (registered rating, max sequence, recorded_at)
    I->>I: effective rating: reported if valid, else last valid (ADR 0013)
    I->>I: classify CREATED / DUPLICATE / CONFLICT, incl. repeats within the batch (ADR 0002)<br/>Tier-2 flags on stored belief merged with the batch (ADR 0005)
    I->>S: insert ingest_batch, then revisions, then update charger
    S->>DB: INSERT ingest_batch, batch INSERT revisions, UPDATE charger, COMMIT
    Note over S,DB: any exception → ROLLBACK (nothing written)<br/>deadlock → re-run the whole unit of work (≤3)
    S-->>I: committed (batchId, recordedAt)
    I->>I: log batch summary (after commit only)
    I-->>R: IngestResult
    R-->>C: 200 {batchId, summary{created, duplicate, conflict, flagged}, samples[outcome, flags]}
```

How the charger reacts to each status code: ADR 0004 and section 6.

## 4. Data model

```mermaid
erDiagram
    CHARGER ||--o{ INGEST_BATCH : "pushes"
    CHARGER ||--o{ SAMPLE_REVISION : "reports"
    INGEST_BATCH ||--o{ SAMPLE_REVISION : "created in"

    CHARGER {
        varchar  id PK
        int      rated_power_w "last valid reported"
        datetime rated_power_changed_at
        varchar  firmware_version
        bigint   max_source_seq "counter-reset detection"
        datetime max_seq_interval
        datetime created_at
        datetime last_push_at "recorded_at of last batch"
    }
    INGEST_BATCH {
        bigint   id PK
        varchar  charger_id FK
        datetime received_at "transaction time"
        int      sample_count
        int      created_count
        int      duplicate_count
        int      conflict_count
        int      flagged_count
    }
    SAMPLE_REVISION {
        bigint   id PK
        varchar  charger_id FK "UK1"
        datetime interval_start "event time, UK1"
        bigint   source_seq "UK1"
        bigint   energy_wh "nullable"
        decimal  temperature_c "nullable"
        int      rated_power_w "effective rating for this push"
        datetime reported_at "raw charger timestamp"
        datetime recorded_at "transaction time"
        bigint   batch_id FK
        set      quality_flags
    }
```

- `sample_revision` is **append-only**. Unique key `(charger_id, interval_start, source_seq)` = idempotency.
- **Belief(charger, interval, asOf)** = the row with max `(recorded_at, source_seq)` where
  `recorded_at <= asOf` (ADR 0001, 0003).
- `recorded_at` is stamped under the charger lock from the database clock and never decreases per charger
  (ADR 0006).

### Worked example (bitemporal)

A 22 kW charger (at most 1 833 Wh per 5 minutes) reports 15:00, 15:05 and 15:10 on day 1, goes offline for
4 hours, then replays its buffer at 19:15. It accidentally includes the three intervals it already delivered.
On day 2, 15:05 is corrected.

| # | interval_start | source_seq | energy_wh | recorded_at | batch outcome |
|---|---|---|---|---|---|
| 1 | 15:00 | 1001 | 100 000 | day 1 15:00:03 | CREATED |
| 2 | 15:05 | 1002 | 101 200 | day 1 15:05:02 | CREATED |
| 3 | 15:10 | 1003 | 102 900 | day 1 15:10:04 | CREATED |
| – | 15:00…15:10 | 1001…1003 | same | day 1 19:15:20 | **3 × DUPLICATE** (not stored) |
| 4…52 | 15:15…19:15 | 1004…1052 | … | day 1 19:15:20 | 49 × CREATED (48 buffered + the current 19:15 sample) |
| 53…217 | 19:20 … day 2 09:00 | 1053…1217 | … | live, one per push | 165 × CREATED |
| 218 | 15:05 | 1218 | 101 650 | day 2 09:00:11 | CREATED (correction) |

- `GET …/readings/2026-11-26T15:05:00Z` → 101 650 (row 218).
- `GET …/readings/2026-11-26T15:05:00Z?asOf=2026-11-26T23:59:00Z` → 101 200 (row 2).
- `GET …/readings/2026-11-26T15:05:00Z/history` → rows 2 and 218.
- `GET …/ingest-batches` → the reconnect batch shows `sample_count=52, created=49, duplicate=3`. That's the
  proof the duplicates arrived and were ignored.
- `GET …/energy?from=2026-11-26T15:00:00Z&to=2026-11-26T15:10:00Z` → 2 900 Wh today, and also 2 900 Wh as
  of day 1. The correction moves energy between the two intervals (1 200 + 1 700 → 1 650 + 1 250), not the
  total.

## 5. Read paths

| Question | Endpoint | Query shape |
|---|---|---|
| Latest reading | `GET /chargers/{id}/readings/latest` | `ORDER BY recorded_at DESC, interval_start DESC, source_seq DESC LIMIT 1` (ADR 0008) |
| Charger X today at 14:00 | `GET /chargers/{id}/readings/{t}` | belief, `asOf = now` |
| …as of yesterday | `GET /chargers/{id}/readings/{t}?asOf=…` | belief, `recorded_at <= asOf` |
| How did 14:00 evolve | `GET /chargers/{id}/readings/{t}/history` | all rows for the interval |
| Energy over a range | `GET /chargers/{id}/energy?from&to[&asOf]` | belief series → deltas, resets, exclusions (ADR 0007) |
| Did my replay land / duplicates | `GET /chargers/{id}/ingest-batches` | batch counters |

## 6. Charger simulator state machine

```mermaid
stateDiagram-v2
    [*] --> Backfill: empty local store
    [*] --> Resume: existing state (sequence, buffer, register, offset)
    Backfill --> Flushing: history generated into buffer
    Resume --> Flushing: missed intervals generated into buffer
    Idle --> Flushing: every PUSH_INTERVAL + PUSH_OFFSET<br/>(samples on the 5-min grid → buffer)
    Flushing --> Idle: 200 and buffer empty
    Flushing --> Flushing: 200, more buffered → next batch<br/>413 → halve batch<br/>422 → dead-letter listed samples, resend rest<br/>400/415 → dead-letter batch
    Flushing --> Backoff: 503 / timeout / refused / 500
    Backoff --> Flushing: sleep random(0, min(5 min, 5 s · 2^n))
    Backoff --> Bisect: same batch failed with 500 ≥ 5 times
    Bisect --> Flushing: send first half alone<br/>single sample still 500 → dead-letter
    note right of Backoff
        New samples keep accumulating
        (bounded FIFO, drop-oldest at 2016)
    end note
```

Fault injection per profile (offline, overlap replay, correction, meter swap, jump, negative, malformed, drift,
missing/hot temperature) is listed in ADR 0012.

## 7. Failure handling at a glance

| Failure | Where it is handled | Result |
|---|---|---|
| Malformed JSON, no/empty `samples` array, bad `chargerId` | REST layer | `400`, nothing stored |
| Body larger than `maxBodyBytes` / more than `maxBatchSize` samples | REST (bytes) / core (count) | `413`, charger splits |
| Missing field or wrong type in one sample, negative energy, future or ancient timestamp, empty sample | core Tier-1 | `422` with every bad index, nothing stored, charger resends the rest |
| Same emission twice in one batch | core classification | `CREATED` + `DUPLICATE`, not a unique-key `500` |
| Register decrease (meter swap), implausible jump, odd temperature, drift | core Tier-2 | stored + flagged, energy maths compensates |
| Missing / absurd `ratedPowerW` | core, effective rating (ADR 0013) | stored + `RATED_POWER_INVALID`, last valid rating used |
| Rating changed (derating) | core, effective rating | registry updated, `RATED_POWER_CHANGED` |
| Replay of known samples | core classification + unique key | `DUPLICATE`, counted, not stored |
| Same key, different content | core classification | `CONFLICT`, first write kept, WARN log |
| Crash / timeout mid-batch | DB transaction | rollback, charger retries, idempotent |
| Concurrent pushes, same charger | `SELECT … FOR UPDATE` on charger row | serialised; `recorded_at` follows lock order |
| Lock wait > 5 s (other push for that charger still running) | store | `503` + `Retry-After`, no server-side retry |
| Deadlock | store | transparent retry of the whole unit of work ≤ 3 |
| DB down (also at startup) | pool starts lazily; store → REST | `503`, charger backs off and buffers |
| Charger counter reset | core, `charger.max_source_seq` | stored + `SEQUENCE_RESET` |
| Charger silent | `charger.last_push_at` | visible in `GET /chargers`. No alerting (out of scope) |
| Unexpected exception | ExceptionMapper | `500` problem+json with correlation id, never a stack trace in the response |
| Batch that always causes `500` | charger | bisected after 5 failures, poison sample dead-lettered (ADR 0012) |

## 8. Extension points (debrief prep)

### Second telemetry source
- Adapter bundle (another JAX-RS resource, an MQTT/OCPP listener, …) that maps to `Sample` and calls
  `IngestService`. Core and storage stay unchanged.
- If two sources can report the **same** charger/interval (e.g. charger meter vs. a grid-side meter), add
  `source_id` to `sample_revision` and to the identity key `(source_id, charger_id, interval_start, source_seq)`.
  Belief is then computed per source. Which source is authoritative becomes an explicit query parameter or a
  policy, not an accident.

### Scaling

Target: thousands of chargers. At 5 000 chargers you get about 17 requests/s **on average**. The average is
misleading in two ways:
- *Boundary stampede.* Chargers sample on the same 5-minute grid. If they also pushed on it, all 5 000 would
  arrive in the same second. Each charger's persisted `PUSH_OFFSET` (0–60 s) spreads them over a minute:
  ~85 requests/s at peak (ADR 0012).
- *Reconnect storms* after an outage: full-jitter backoff spreads them out, and each charger's buffer arrives
  as a few large batches instead of hundreds of small ones.

1. **Stateless backend replicas** behind a load balancer. The per-charger row lock keeps correctness across
   replicas, with no in-memory coordination, and `recorded_at` comes from the database clock, so replica
   clock skew can't reorder revisions (ADR 0006).
2. **`current_sample` projection** (`charger_id, interval_start` PK → latest revision id), upserted in the same
   transaction. "Now" queries become point lookups. `sample_revision` stays the source of truth for `asOf`.
3. **Partition `sample_revision` by `interval_start`** (monthly range partitions) for pruning and cheap
   retention. MySQL requires every unique key, the primary key included, to contain the partitioning column,
   and doesn't support foreign keys on partitioned InnoDB tables. So: the primary key becomes
   `(charger_id, interval_start, source_seq)` (the identity key, dropping the surrogate `id`), and the foreign
   keys go, with the ingest transaction as the only writer to guarantee integrity.
4. **Daily energy rollups** per charger, recomputed when a revision touches that day.
5. **Ingest via a broker** (Kafka/MQTT) when push volume or backend availability demands it. Acknowledge only
   after the durable write, partition by `charger_id` to keep per-charger ordering, and drop the row lock in
   favour of partition ownership.
6. Beyond a single MySQL: shard by `charger_id`, or move telemetry to a time-series store behind the same SPI.

## 9. Assumptions and open points

- No real sample data exists. The payload format and the meaning of `sequence` are our own contract (ADR 0002,
  0012).
- **Open question for Smappee: is the register value for label `T` read at `T` or at `T+5m`?** We assume
  at `T` (ADR 0006). "The timestamp is the start of the interval the sample describes" and "provisional
  values later superseded" both fit reading at `T+5m` slightly better. The difference is contained: simulator
  emission timing and a one-label shift in the energy baseline.
- Chargers report their rated power in every push and we trust it within a sanity range (1 kW … 350 kW). A
  charger lying within that range weakens its own jump check. A cross-check against an asset database is
  deferred (ADR 0013).
- Open question for Smappee: can a charger report its meter's serial number? That would make meter swaps
  explicit instead of inferred from a register drop.
- Temperature operating range (−40 … 90 °C) is a guess. It's configurable.
- Schema evolution relies on recreating the volume. There's no migration tool yet (ADR 0010).
- Auth, alerting on silent chargers, retention and OpenAPI generation are out of scope or cut for time.
