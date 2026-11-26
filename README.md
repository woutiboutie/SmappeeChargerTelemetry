# Charger Telemetry Explorer

An OSGi backend (Apache Felix) that ingests EV-charger energy samples over REST into MySQL. Every revision is kept
append-only and bitemporal, so you can ask what the backend believed at any earlier time. A Java charger simulator
produces realistic, messy data for it.

Status: end to end. The full reactor (`mvn -B verify`, including the MySQL Testcontainers ITs), the Felix runtime and the
compose stack run together, and `scripts/smoke.sh` passes against `docker compose up`. The Felix runtime bundle list is
recomputed at package time; `telemetry-app.bndrun` blacklists the duplicate `javax.ws.rs` and `javax.servlet` providers
so the resolved set does not depend on the local Maven repository.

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

## Documentation

- [Architecture sketch](docs/architecture.md): deployment, bundles and services, ingest flow, data model, read paths
- [Architecture decision records](docs/adr/README.md): one decision each, ADRs 0001 to 0013
- [Architecture review](docs/reviews/2026-11-26-architecture-review.md): pitfalls found before implementation
