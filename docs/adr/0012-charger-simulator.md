# 0012. Charger simulator: buffering, retry/backoff and messiness

- **Status:** Accepted
- **Date:** 2026-11-26

## Context

- At least three chargers, each in its own container, pushing every 5 minutes over REST.
- They must produce real-world messiness for the endpoint to defend against.
- Bonus: configurable cadence and retry/backoff for buffering and replay, with a justification.
- Reviewers will run `docker compose up` and won't wait hours for interesting data.
- No sample data is available (*Clarification*). The payload format is ours to define.

## Decision

**Implementation:** a small plain Java 21 application (`simulator/`), no framework: `java.net.http.HttpClient`
plus Jackson. Same toolchain as the backend, built in the same multi-stage Docker build. One image, three
containers, each configured through environment variables.

**Push contract** (consumed by ADR 0004):

```http
POST /api/v1/chargers/charger-001/samples
Content-Type: application/json

{
  "charger": { "ratedPowerW": 22000, "firmwareVersion": "2.4.1" },
  "samples": [
    { "timestamp": "2026-11-26T14:00:02Z", "sequence": 18234, "energyWh": 1564630, "temperatureC": 31.5 }
  ]
}
```

The `charger` object is filled from `RATED_POWER_W` and `FIRMWARE_VERSION` (ADR 0013).

**Behaviour**

1. **Backfill on first start only:** if the local store is empty, generate the past `BACKFILL_HOURS`
   (default 24) of history and push it in batches, so the API has data within seconds. On a restart with
   existing state the charger **resumes**: it continues from the last interval it emitted, with its
   persisted register value. Intervals it "slept through" are generated as if it had kept measuring (a
   real charger keeps metering while its uplink is down) and queued. Re-running the backfill on every
   restart would re-emit 288 already-delivered intervals with new sequences, i.e. 288 bogus corrections per
   `docker compose restart`.
2. **Sampling vs pushing.** Samples are taken on the fixed 5-minute grid (`:00, :05, …`), because that grid
   is the backend's data model (ADR 0006); it isn't configurable. Pushing is: every `PUSH_INTERVAL`
   (default `PT5M`, i.e. every sample is pushed as soon as it exists) the charger flushes its buffer.
   `PT15M` sends three samples per request: fewer requests and radio wake-ups for slightly staler data.
   - **Push offset.** Each charger waits a stable `PUSH_OFFSET` after the boundary before pushing (default:
     random 0–60 s, picked on first start and persisted). Without it every charger in a fleet fires in the
     same second of every 5-minute boundary: with 5 000 chargers that's 5 000 requests per second for one
     second, not the 17/s average. Jitter on retries alone doesn't fix the steady state.
3. **Sequence:** monotonically increasing per charger, incremented per emitted sample (new or correction)
   (ADR 0002).
4. **Buffer:** FIFO, bounded by `BUFFER_MAX_SAMPLES` (default 2016 = 7 days). When full, drop the oldest and log
   it.
5. **Local persistence, one store per charger:** a real charger keeps its backlog in its own on-board flash
   so it survives a cloud outage *and* a reboot during that outage. The simulator mirrors this:
   - Every charger container mounts its **own** named volume at `/var/lib/charger` (`charger-001-state`,
     `charger-002-state`, …). No volume, directory or buffer service is shared between chargers.
   - The store holds `state.json` and `dead-letter.jsonl` (samples rejected with `400`/`415`/`422`, or
     isolated as poison, see below). `state.json` contains everything needed to continue as the same
     device: sequence counter, buffered samples, the **meter register value** and the last emitted
     interval, the push offset, the charging-session state, and a ring of the last ~20 acknowledged samples
     (the material for `REPLAY_OVERLAP`). Without the register value, every restart would look like a meter
     swap.
   - **Write-ahead:** a new sample is in the store *before* the first send attempt. It's removed only after a
     `200` (or moved to the dead-letter file). A crash between "measured" and "acknowledged" never loses a
     sample.
   - **Crash-safe writes:** `state.json` is written to a temp file, `fsync`ed and atomically renamed. The
     sequence increment and the buffer append are one write, so a crash can't produce two samples with the
     same sequence. At ≤ 2016 samples (~200 KB), rewriting the file per change is cheap.
6. **Flush:** send up to `MAX_BATCH_SIZE` (default 500) samples per request, oldest first. React to the response
   as defined in ADR 0004. On `413`, halve the batch; a single sample that still gets `413` is dead-lettered.

**Retry/backoff** (on 5xx, 503, timeout, connection refused):
- Exponential backoff with **full jitter**: `sleep = random(0, min(RETRY_MAX, RETRY_BASE × 2^attempt))`.
  Defaults `RETRY_BASE=PT5S`, `RETRY_MAX=PT5M`, unlimited attempts. New samples keep being buffered meanwhile.
- **Why these values:**
  - *Full jitter* — after a backend outage, thousands of chargers reconnecting at the same moment would
    hammer the recovering backend in sync. Jitter spreads them out. This matters more than the exact base.
  - *Cap = cadence (5 min)* — a charger never waits longer than one push interval to find out the backend is
    back, so the backlog never grows by more than about one sample per retry window.
  - *Base 5 s* — short blips (a deploy, a DB failover) recover within seconds, without a retry storm.
  - *Unlimited attempts* — dropping data because a retry counter ran out would be the wrong trade-off. The
    bounded buffer is the actual limit.
  - *Retries resend the identical batch* — safe because ingestion is idempotent (ADR 0002).
- **Poison batches.** Unlimited retries plus a FIFO have one failure mode: a batch that makes the backend
  fail *deterministically* (a `500` caused by one odd sample hitting a server bug) is retried forever, and
  everything behind it waits until the buffer overflows and drops the oldest data. So `503`, timeouts and
  connection errors are retried as above, indefinitely, but after `POISON_THRESHOLD` (default 5)
  consecutive `500`s for the same batch the charger **bisects**: it sends the first half alone. Halves that
  succeed are acknowledged; the failing half is split again. A single sample that still gets `500`
  `POISON_THRESHOLD` times is dead-lettered and logged at ERROR. Cost: a few extra requests during a
  genuine backend-wide `500` outage. That's why the backend must use `503`, not `500`, for "unavailable"
  (ADR 0011).

**Messiness:** profiles chosen per container with `PROFILE`. Each fault has its own probability, also
overridable through env:

| Fault | Effect | Expected backend reaction |
|---|---|---|
| `OFFLINE` | Stop sending for N intervals, then replay the buffer | Out-of-order backfill, `CREATED` |
| `REPLAY_OVERLAP` | Resend the last k already-acknowledged samples with a backlog flush | `DUPLICATE` counts |
| `CORRECTION` | Re-emit a past interval with an adjusted value and a new sequence | New revision, visible in `/history` |
| `METER_SWAP` | Register restarts at 0 (or a random offset) | `REGISTER_DECREASE`, energy `resets[]` |
| `JUMP` | Add a large impossible increment | `IMPLAUSIBLE_JUMP`, energy `excluded[]` |
| `NEGATIVE` | Negative `energyWh` in one sample | `422`, sample dead-lettered, rest resent |
| `MALFORMED` | Send an **extra** request with broken JSON, built from a copy and never from the buffer | `400`, the garbage is dead-lettered; no real sample is affected |
| `CLOCK_DRIFT` | Offset timestamps by ±(5–90) s | Snapped, `CLOCK_DRIFT` flag |
| `NO_TEMPERATURE` | Omit `temperatureC` | Stored, `MISSING_TEMPERATURE` |
| `HOT` | Temperature 95–110 °C | Stored, `TEMPERATURE_OUT_OF_RANGE` |
| `BAD_RATING` | `ratedPowerW` omitted, `0` or `5 000 000` | Stored, `RATED_POWER_INVALID`, last valid rating used |
| `DERATE` | `ratedPowerW` switches 22 000 → 11 000 for a while | `RATED_POWER_CHANGED`, tighter jump check |

Default compose setup:
- `charger-001` (22 kW) — `clean`: only drift and rare missing temperature.
- `charger-002` (11 kW) — `flaky`: offline periods, overlapping replays, corrections, a derate period.
- `charger-003` (22 kW) — `garbage`: meter swap, jumps, negatives, malformed payloads, hot readings, bad
  ratings.

Compose wiring (abridged):

```yaml
x-charger: &charger
  build: ./simulator
  environment: &charger-env
    INGEST_URL: http://backend:8080/api/v1
    PUSH_INTERVAL: PT5M

services:
  charger-001:
    <<: *charger
    environment: { <<: *charger-env, CHARGER_ID: charger-001, PROFILE: clean,   RATED_POWER_W: 22000 }
    volumes: [ "charger-001-state:/var/lib/charger" ]
  charger-002:
    <<: *charger
    environment: { <<: *charger-env, CHARGER_ID: charger-002, PROFILE: flaky,   RATED_POWER_W: 11000 }
    volumes: [ "charger-002-state:/var/lib/charger" ]
  charger-003:
    <<: *charger
    environment: { <<: *charger-env, CHARGER_ID: charger-003, PROFILE: garbage, RATED_POWER_W: 22000 }
    volumes: [ "charger-003-state:/var/lib/charger" ]

volumes:
  charger-001-state:
  charger-002-state:
  charger-003-state:
  mysql-data:
```

Power draw follows simple charging sessions (idle → ramp → plateau near rated power → taper), so energy curves
look realistic.

## Consequences

- The demo is meaningful straight after `docker compose up`, and each backend defence is exercised by a named,
  reproducible fault.
- `PUSH_INTERVAL` controls how often data leaves the charger, not how much data there is. Lowering it below
  `PT5M` only adds empty flushes. That's deliberate: an earlier idea (`PT30S` producing several revisions per
  interval) would have re-labelled register readings taken at 14:02 as the 14:00 reading, and with
  half-up snapping a 14:02:30 push lands on 14:05. For a livelier demo, raise the fault probabilities
  (`CORRECTION`, `REPLAY_OVERLAP`) or `BACKFILL_HOURS`.
- A `MALFORMED` fault must never wrap buffered samples: a `400` is not retryable, so real data inside it would
  be dead-lettered.
- The simulator holds real logic (buffer, sequence, backoff) and needs its own unit tests for the backoff
  calculation and response handling.
- Outages can be demoed per charger: `docker compose stop backend` and each charger builds its own backlog.
  `docker compose restart charger-002` during the outage keeps that charger's backlog and sequence. After
  `docker compose start backend` each charger replays independently, with its own jitter.
- `docker compose down -v` wipes the chargers' local state along with the database. That's a full reset, as
  intended.
- Chargers don't need `depends_on` the backend. Starting before it is ready simply exercises the retry path.

## Alternatives considered

- **Python simulator.** Quicker to write, but a second toolchain in the build and in the reviewers' heads.
- **Fixed-interval retries.** Simpler, but they synchronise chargers after an outage (thundering herd).
- **Persisting nothing (in-memory buffer).** Simpler, but a container restart would reset the sequence and
  produce `CONFLICT`s. That is exactly the failure ADR 0002 warns about.
- **One shared volume (a subdirectory per charger).** Fewer compose lines, but it couples independent devices
  into one failure domain (a full or corrupted volume hits every charger) and doesn't look like real
  hardware.
- **A central buffer service (Redis, a broker).** That's cloud-side infrastructure. It would fail together with
  the backend whose outage the buffer is meant to survive.
- **SQLite per charger.** Transactional and robust, but adds a native dependency for a ~200 KB FIFO. A single
  file with atomic rename is enough.
