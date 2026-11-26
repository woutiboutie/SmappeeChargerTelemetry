# Stress test

A closed-loop load test for the REST API, plus the results of the first baseline and the quick wins it led to
([REPORT.md](REPORT.md)).

## Run it

Requirements: Java 21, Docker Compose or Podman with `docker-compose`, ports 8080 and 3306 free (stop the dev stack first).

```sh
perf/run.sh baseline
```

`run.sh` builds the backend image from the working tree, tagged `telemetry-backend:perf` so the dev image is left
alone. It starts MySQL and the backend under a **separate compose project** (`telemetry-perf`) with their own volumes,
so the dev stack and its data are not touched. The database starts empty for every run and is removed afterwards
(`down -v`). The simulated chargers are not started.

Results land in `perf/results/`:

| File | Content |
|---|---|
| `<label>.md` | Per stage: throughput, latency percentiles and status codes per endpoint |
| `<label>.tsv` | The same, machine-readable; input for `compare` |
| `<label>-stats.tsv` | Container CPU time and memory, sampled every ~2 s (Podman only; without Podman the report has no CPU figures) |
| `<label>-console.log`, `<label>-backend.log` | Raw output (git-ignored) |

Compare two runs:

```sh
java perf/StressTest.java compare perf/results/baseline.tsv perf/results/after.tsv perf/results/comparison.md
```

Options for `run.sh` (passed to `StressTest.java run`): `--stage-seconds` (default 30), `--warmup-seconds` (5),
`--seed-chargers` (40), `--seed-days` (7). The load generator can also run on its own against any URL:
`java perf/StressTest.java run --base http://host:8080 --label name`.

## What it does

1. **Seed.** 40 chargers × 7 days of 5-minute samples (2 016 intervals each), pushed in batches of 288, plus about 5 %
   corrections (a second revision of the same interval), so belief queries have revisions to choose from.
2. **Stages.** Each stage starts N virtual users (Java virtual threads), warms up 5 s, then records every request for
   30 s. Closed loop: each user sends the next request as soon as the previous one answers, so throughput is what the
   backend sustains at that concurrency, and latency includes queueing in the backend.

| Stage | Load |
|---|---|
| `ingest-live c=16` / `c=64` | 16 / 64 chargers, each pushing one new 5-minute sample per request (normal operation) |
| `ingest-backlog c=16 batch=100` | 16 chargers replaying a backlog, 100 samples per request (after an outage, ADR 0012) |
| `read-mix c=16` / `c=64` | Reads on the seeded chargers: 30 % latest, 20 % reading at an interval, 15 % one-day series, 15 % 7-day energy, 8 % history, 7 % ingest batches, 5 % charger list |
| `mixed` | 32 live-ingest users and 32 read users at the same time |

Every charger pushes only from its own user, so there is no lock contention on one charger row: that is the realistic
case (one push per charger at a time). Live chargers start 80 days back and move forward one interval per request; a
charger that gets close to the present rolls over to a fresh id, so no sample is ever rejected as too new or too old.

## Caveats

- Everything runs on one machine: the load generator on the host, MySQL and the backend in the Podman VM
  (9 vCPU, 8 GiB on the machine this was written on). Absolute numbers depend on that machine; compare runs on the
  same machine only.
- Closed loop measures capacity, not latency under a given arrival rate. The real arrival pattern (5 000 chargers,
  ~17 req/s on average, ~85 req/s at the boundary peak; architecture §8) is far below what a single backend sustains here.
- Each stage's data stays in the database for later stages, so later stages run against a larger table.
