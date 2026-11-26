# Charger simulator

A plain Java 21 application (not an OSGi bundle) that behaves like one EV charger. Each container runs one
instance, configured entirely through environment variables. Design: ADR 0012, with ADRs 0002, 0004, 0006 and
0013 for the push contract, and `docs/architecture.md` section 6 for the state machine.

## What it does

- **First start:** generates `BACKFILL_HOURS` of history on the 5-minute grid and pushes it in batches.
- **Restart:** resumes from `state.json` (sequence, buffer, meter register, last interval, push offset,
  charging session, the ring of acknowledged samples). Intervals it slept through are generated and queued. It
  does not backfill again.
- **Pushing:** every `PUSH_INTERVAL` plus a persisted `PUSH_OFFSET`, `POST {INGEST_URL}/chargers/{CHARGER_ID}/samples`.
  The buffer is a bounded FIFO (`BUFFER_MAX_SAMPLES`, drop-oldest with a log line).
  A batch is frozen once and every retry resends the identical body; samples measured during backoff wait for the
  next batch. The poison counter and the backoff restart when the outcome changes from 503 to 500 or back.
- **Responses:** 200 acknowledges. 413 halves the batch, and a single sample is dead-lettered. 422 dead-letters
  the listed indices and resends the rest. 400 and 415 dead-letter the batch. 500 retries with backoff and, after
  `POISON_THRESHOLD` consecutive 500s for one batch, bisects it. A single poison sample is dead-lettered with an
  ERROR log. 503, timeouts, refused connections and other statuses retry with full jitter:
  `random(0, min(RETRY_MAX, RETRY_BASE * 2^attempt))`, without limit.
- **Persistence:** `state.json` is written to a temp file, fsynced and atomically renamed. A sample is written
  before its first send. `dead-letter.jsonl` is append-only. An unreadable `state.json` stops the process rather
  than starting over.

## Configuration

| Variable | Default | Meaning |
|---|---|---|
| `CHARGER_ID` | (required) | Charger id, `[A-Za-z0-9][A-Za-z0-9._-]{0,63}` |
| `INGEST_URL` | `http://localhost:8080/api/v1` | API base URL |
| `PROFILE` | `clean` | `clean`, `flaky` or `garbage` (fault probabilities, see below) |
| `RATED_POWER_W` | `22000` | Rated power, reported in every push |
| `FIRMWARE_VERSION` | `2.4.1` | Reported firmware version |
| `PUSH_INTERVAL` | `PT5M` | How often the buffer is flushed (ISO-8601 duration) |
| `PUSH_OFFSET` | random 0-60 s, persisted | Seconds after the push boundary |
| `BACKFILL_HOURS` | `24` | History generated on first start |
| `BUFFER_MAX_SAMPLES` | `2016` | Buffer bound (7 days at 5 minutes) |
| `MAX_BATCH_SIZE` | `500` | Samples per request |
| `RETRY_BASE` | `PT5S` | Backoff base |
| `RETRY_MAX` | `PT5M` | Backoff cap |
| `POISON_THRESHOLD` | `5` | Consecutive 500s for one batch before bisecting |
| `STATE_DIR` | `/var/lib/charger` | Directory of `state.json` and `dead-letter.jsonl` |
| `FAULT_<NAME>_PROBABILITY` | per profile | Override one fault, for example `FAULT_NEGATIVE_PROBABILITY=0.2` |

Fault names: `OFFLINE`, `REPLAY_OVERLAP`, `CORRECTION`, `METER_SWAP`, `JUMP`, `NEGATIVE`, `MALFORMED`,
`CLOCK_DRIFT`, `NO_TEMPERATURE`, `HOT`, `BAD_RATING`, `DERATE`. Per-interval faults are rolled once per emitted
sample. `REPLAY_OVERLAP`, `MALFORMED` and `BAD_RATING` are rolled once per push.

Profiles, as in the default compose setup: `clean` adds only clock drift and rare missing temperature. `flaky`
adds offline periods, overlapping replays, corrections and derating. `garbage` adds meter swaps, jumps,
negatives, malformed requests, hot readings and bad ratings.

## Build and run

```sh
mvn -B -pl simulator -am package        # produces simulator/target/simulator.jar (executable)
CHARGER_ID=charger-001 INGEST_URL=http://localhost:8080/api/v1 STATE_DIR=/tmp/charger java -jar simulator/target/simulator.jar
```

## Tests

`mvn -B -pl simulator test` runs JUnit 5 tests with an injectable clock and random source, and a local
`com.sun.net.httpserver` standing in for the backend. They cover backoff, configuration, the state store
(round-trip, a crash before rename, a corrupt file), the session model, and every response path, including
bisection, 413 halving, 422 indices, the buffer bound, restart without re-backfill, persisted offsets, the
MALFORMED isolation, per-profile faults and the wire effect of each fault (CORRECTION stays within 50 Wh of the
original, and a poison batch is dead-lettered after an outage without growing).
