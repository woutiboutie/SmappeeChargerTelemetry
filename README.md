# Charger Telemetry Explorer

An OSGi backend (Apache Felix) that ingests EV-charger energy samples over REST into MySQL. Every revision is kept
append-only and bitemporal, so you can ask what the backend believed at any earlier time. A Java charger simulator
produces realistic, messy data for it.

Status: foundation only. The modules compile and carry their contracts; the implementations are being built.

## Layout

| Module | Role |
|---|---|
| `telemetry-api` | Exported contract: records, service interfaces, error types |
| `telemetry-spi` | Storage SPI: per-charger unit of work, read queries, charger registry |
| `telemetry-core` | Validation, plausibility, energy derivation, service implementations (private) |
| `telemetry-store-mysql` | JDBC implementation of the SPI |
| `telemetry-rest` | JAX-RS resources and problem+json mapping |
| `telemetry-app` | Runtime assembly (Felix launch configuration) |
| `simulator` | Plain Java charger simulator (not a bundle) |

Dependencies point inward: `rest -> api <- core -> spi <- store-mysql`.

## Build and test

Requirements: Java 21 and Maven 3.9.

```sh
mvn -B verify
```

Unit tests run under surefire. Integration tests (`*IT.java`) run under failsafe in the `verify` phase.
Integration tests use Testcontainers, so they need a container runtime. With Podman on macOS:

```sh
export DOCKER_HOST=unix://<podman machine socket>   # `podman machine inspect` shows the path
export TESTCONTAINERS_RYUK_DISABLED=true
mvn -B verify
```

## Documentation

- [Architecture sketch](docs/architecture.md): deployment, bundles and services, ingest flow, data model, read paths
- [Architecture decision records](docs/adr/README.md): one decision each, ADRs 0001 to 0013
- [Architecture review](docs/reviews/2026-11-26-architecture-review.md): pitfalls found before implementation
