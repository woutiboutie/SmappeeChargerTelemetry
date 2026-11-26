# Charger Telemetry Explorer

An OSGi backend (Apache Felix) that ingests EV-charger energy samples over REST into MySQL. Every revision is kept
append-only and bitemporal, so you can ask what the backend believed at any earlier time. A Java charger simulator
produces realistic, messy data for it.

Status: end to end. The full reactor (`mvn -B verify`, including the MySQL Testcontainers ITs), the Felix runtime and the
compose stack run together, and `scripts/smoke.sh` passes against `docker compose up`. The Felix runtime bundle list is
recomputed at package time; `telemetry-app.bndrun` blacklists the duplicate `javax.ws.rs` and `javax.servlet` providers
so the resolved set does not depend on the local Maven repository.

What was cut and why, the open questions, and how AI was used: see [Scope, cuts and time](#scope-cuts-and-time),
[Open questions](#open-questions) and [How this was built with AI](#how-this-was-built-with-ai).

## Layout

| Module | Role |
|---|---|
| `telemetry-api` | Exported contract: records, service interfaces, error types |
| `telemetry-spi` | Storage SPI: per-charger unit of work, read queries, charger registry |
| `telemetry-core` | Validation, plausibility, energy derivation, service implementations (private) |
| `telemetry-store-mysql` | JDBC implementation of the SPI, `db/init` schema |
| `telemetry-rest` | JAX-RS resources and problem+json mapping |
| `telemetry-app` | Runtime assembly: bndrun for an executable Felix jar, Configurator JSON |
| `simulator` | Plain Java charger simulator (not a bundle) |
| `docker/` | Dockerfiles for the backend and the simulator |

Dependencies point inward: `rest -> api <- core -> spi <- store-mysql`.

## Quick start

Requirements: Docker Compose (or Podman with a compose provider), plus Java 21 and Maven 3.9 for local builds.

```sh
docker compose up --build
```

This starts:

- `mysql` (MySQL 8.4) with the schema from `db/init/` on first start,
- `backend` on <http://localhost:8080> (REST base path `/api/v1`),
- `charger-001` (clean, 22 kW), `charger-002` (flaky, 11 kW), `charger-003` (garbage, 22 kW). Each has its own state volume.

The chargers start before the backend on purpose. They buffer and retry until it answers.

Wait until the backend is healthy, then check it:

```sh
docker compose ps
curl -s http://localhost:8080/api/v1/health
scripts/smoke.sh http://localhost:8080
```

Credentials come from the environment and have local defaults: `MYSQL_DATABASE`, `MYSQL_USER`, `MYSQL_PASSWORD`,
`MYSQL_ROOT_PASSWORD`. Put overrides in a `.env` file next to `docker-compose.yml` or export them in your shell.
Reset everything, including the chargers' local state and the database, with `docker compose down -v`.

### Podman

With Podman on macOS, start the machine and point the compose client at its socket:

```sh
podman machine start
podman machine inspect --format '{{.ConnectionInfo.PodmanSocket.Path}}'
export DOCKER_HOST=unix://<that path>
```

`docker-compose` (the standalone v2 binary) talks to Podman through `DOCKER_HOST`. `docker compose` works the same way
when the Podman docker-compatible API is enabled.

## API examples

Base path `/api/v1`. Instants are ISO-8601 with an offset (ADR 0006). Use `Z` or URL-encode a `+` offset, because a
`+` in a query string is read as a space (ADR 0011). The examples below use `Z`.

Push a batch (one 5-minute sample; a charger normally pushes every five minutes):

```sh
curl -s -X POST http://localhost:8080/api/v1/chargers/demo-001/samples \
  -H 'Content-Type: application/json' \
  -d '{
        "charger": { "ratedPowerW": 22000, "firmwareVersion": "1.0.0" },
        "samples": [
          { "timestamp": "2026-11-26T14:00:00Z", "sequence": 1, "energyWh": 1000000, "temperatureC": 31.5 }
        ]
      }'
```

Replay the same batch: the response reports `DUPLICATE` for every sample (ADR 0002).

Latest reading, reading at an interval, and as of a moment:

```sh
curl -s http://localhost:8080/api/v1/chargers/demo-001/readings/latest
curl -s http://localhost:8080/api/v1/chargers/demo-001/readings/2026-11-26T14:00:00Z
curl -s "http://localhost:8080/api/v1/chargers/demo-001/readings/2026-11-26T14:00:00Z?asOf=2026-11-26T15:00:00Z"
```

Series and energy over a range (`from` and `to` are inclusive, at most 31 days):

```sh
curl -s -G http://localhost:8080/api/v1/chargers/demo-001/readings \
  --data-urlencode "from=2026-11-26T14:00:00+01:00" --data-urlencode "to=2026-11-26T15:00:00+01:00"
curl -s -G http://localhost:8080/api/v1/chargers/demo-001/energy \
  --data-urlencode "from=2026-11-26T13:00:00Z" --data-urlencode "to=2026-11-26T15:00:00Z"
```

Revision history of one interval, recent pushes, charger list:

```sh
curl -s "http://localhost:8080/api/v1/chargers/demo-001/readings/2026-11-26T14:00:00Z/history?limit=20"
curl -s "http://localhost:8080/api/v1/chargers/demo-001/ingest-batches?limit=10"
curl -s "http://localhost:8080/api/v1/chargers?limit=50"
```

Errors use `application/problem+json` (RFC 9457): `400` for an unusable request, `404` for an unknown charger on reads,
`413` for an oversized batch, `422` for a batch with unusable samples (nothing is stored), `503` with `Retry-After`
when the database is down or the same charger is still being written.

## Outage demo

This shows the buffering and replay behaviour from ADR 0012.

```sh
docker compose stop backend
# wait a few minutes: charger-001..003 keep measuring and buffer locally
docker compose restart charger-002   # its backlog and sequence survive in charger-002-state
docker compose start backend
# each charger replays its backlog with its own jitter; watch the batches arrive
curl -s "http://localhost:8080/api/v1/chargers/charger-002/ingest-batches?limit=20"
```

`docker compose down -v` wipes the chargers' state along with the database. That is a full reset.

## Tests

Unit tests run under surefire. Integration tests (`*IT.java`) run under failsafe in the `verify` phase and use
Testcontainers, so they need a container runtime:

```sh
mvn -B verify
```

With Podman on macOS, export the socket first and disable the Ryuk reaper:

```sh
export DOCKER_HOST=unix://<podman machine socket>   # see the Podman section above
export TESTCONTAINERS_RYUK_DISABLED=true
mvn -B verify
```

The API smoke test runs against a running stack:

```sh
scripts/smoke.sh http://localhost:8080
```

## Runtime notes

- The backend is a single executable jar, `telemetry-app/target/telemetry-app.jar`, built by bnd from
  `telemetry-app/telemetry-app.bndrun`. Felix framework, SCR, ConfigAdmin with the Configurator (JSON in
  `telemetry-app/src/main/resources/OSGI-INF/configurator/`), Felix HTTP Jetty on port 8080, the Aries JAX-RS
  whiteboard, pax-jdbc with HikariCP and MySQL Connector/J. Run locally with `java -jar telemetry-app/target/telemetry-app.jar`.
- Outside compose the DataSource settings fall back to `MYSQL_HOST=localhost`, `MYSQL_PORT=3306`,
  `MYSQL_DATABASE=telemetry`, `MYSQL_USER=telemetry`, `MYSQL_PASSWORD=telemetry`. Override them in the environment.
  The pool starts even when MySQL is down (`hikari.initializationFailTimeout=-1`) and retries on first use.
- The `-runbundles` list in the bndrun is recomputed at build time by the bnd resolver.

## Scope, cuts and time

**Time.** About two hours on 26 November (06:33–08:32, per the session logs and git), plus reading the case and
sending clarifying questions on 20 November. That is within the 3-hour budget, but the output is not: roughly
6 000 lines of production Java and 5 000 lines of tests. That volume is what AI implementation produces, not what I
wrote by hand.

**Where I spent my own time.** On the parts the case evaluates and that an agent cannot settle on its own:
clarifying questions to Smappee, the design decisions (ADRs 0001–0013), correcting the design, and an adversarial
review *before* any code existed. Implementation was delegated to implement → review loops against that spec
([How this was built with AI](#how-this-was-built-with-ai)).

**What I cut, and why:**

| Cut | Why | Where it would go |
|---|---|---|
| Authentication | Out of scope per the case | |
| Alerting on silent chargers | `lastPushAt` is visible in `GET /chargers`; alerting belongs in monitoring, not in this service | architecture §7 |
| Retention and erasure | Rows are append-only and never deleted; that needs an explicit out-of-band job | ADR 0001 |
| Schema migrations | An init script is enough while the schema is new; schema changes mean `docker compose down -v`. Flyway or Liquibase next | ADR 0010 |
| OpenAPI spec | ADR 0011 and the examples above are the contract | ADR 0011 |
| Per-sample arrival log | Duplicates are counted per batch (`ingest_batch`), not stored one by one. Enough to show *that* they arrived | ADR 0002 |
| Table of rejected pushes | Rejections are logged, not stored | ADR 0004 |
| Automatic replay of dead-lettered samples | The simulator keeps them in `dead-letter.jsonl`; replay is manual | ADR 0004, 0012 |
| Boot epoch in the idempotency key | A counter reset is detected and flagged (`SEQUENCE_RESET`) instead | ADR 0002 |
| Checking reported rated power against an asset database | Trusted within a sanity range (1–350 kW) | ADR 0013 |
| Scaling work: `current_sample` projection, daily energy rollups, partitioning, a broker | Not needed for three chargers; designed, not built | architecture §8 |
| Metrics and tracing | Structured log lines per batch and per rejection only | |

**Known gaps.** Nothing in `mvn verify` starts the Felix runtime, so a wiring bug (like the duplicate-bundle 404
found during the build) is caught only by `scripts/smoke.sh` against the compose stack. Three minor review findings
were left open; they are listed in [docs/plans](docs/plans/README.md#4-left-open-on-purpose).

**With more time, I would:**

- Add a test that starts the Felix runtime in the build (bnd testing or Pax Exam).
- Settle the open questions below with Smappee and adjust the energy baseline if needed.
- Add the `current_sample` projection once "now" queries matter at volume (architecture §8).
- Keep the scope tighter. The API, the simulator's fault model and the docs go beyond the minimum the case asks
  for. Generated code is cheap to write, but each line is something I have to be able to explain and change.

## Open questions

Assumptions I made where the case and Smappee's answers leave room. The full list is in
[architecture §9](docs/architecture.md#9-assumptions-and-open-points).

- **Is the register value for label `T` read at `T` or at `T+5m`?** I assume at `T` (ADR 0006). If it is `T+5m`,
  energy over a range shifts by one label at the edges. The change is contained.
- **Can a charger report its meter's serial number?** That would make meter swaps explicit instead of inferred from
  a register drop (ADR 0007, 0013).
- **What exactly is the source `sequence`?** The case doesn't define it, so I defined it as a per-charger counter
  that goes up for every emitted sample, corrections included (ADR 0002). Idempotency depends on it.

## How this was built with AI

Short version (details, prompts and the per-part plans in [docs/plans](docs/plans/README.md)):

1. **Ask before building.** Clarifying questions to Smappee, each with a proposed answer.
2. **Specify.** Claude Code drafted the ADRs and architecture from the case and the answers. I corrected it: asked
   for every hidden assumption, added charger metadata to every push (ADR 0013), and gave each charger its own local
   persistence instead of a shared buffer (ADR 0012).
3. **Attack the spec.** A separate session reviewed the design adversarially before any code. It found 16 issues
   that would have broken in production ([review log](docs/reviews/2026-11-26-architecture-review.md)).
4. **Build in loops.** The contracts (`telemetry-api`, `telemetry-spi`) were built and frozen first. Then each part
   ran in its own worktree: Haiku implemented, Opus reviewed read-only and ran the build, repeating until there were
   no blocker or major findings. Merges were one at a time, each with a full build. The last stage ran the whole
   stack with `docker compose up`.
5. **Verify myself.** `mvn -B verify` (243 tests, MySQL integration tests included) and `scripts/smoke.sh` against
   a fresh clone.

## Documentation

- [Architecture sketch](docs/architecture.md): deployment, bundles and services, ingest flow, data model, read paths
- [Architecture decision records](docs/adr/README.md): one decision each, ADRs 0001 to 0013
- [Architecture review](docs/reviews/2026-11-26-architecture-review.md): pitfalls found before implementation
- [Plans and AI workflow](docs/plans/README.md): prompts, corrections and the implement → review plans
- [Stress test](perf/README.md) and its [report](perf/REPORT.md): baseline, quick wins, before/after numbers
