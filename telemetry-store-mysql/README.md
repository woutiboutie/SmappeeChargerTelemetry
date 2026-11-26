# telemetry-store-mysql

MySQL/JDBC implementation of the storage SPI (`telemetry-spi`). Private bundle; provides `SampleStore`,
`ChargerRegistry` and the `HealthCheck` named `database`. Schema: `../db/init/001-schema.sql`.

## Requirements on the DataSource

The bundle consumes one `javax.sql.DataSource` service with `dataSourceName=telemetry`. The pool and URL belong to the
deployment (`telemetry-app`), but the store depends on these settings (ADR 0006, 0010):

| Setting | Why |
|---|---|
| `sessionVariables=innodb_lock_wait_timeout=5` | per-charger lock wait is 5 s; a longer wait would hold pooled connections |
| `rewriteBatchedStatements=true` | revision batches are sent as one batch insert |
| `connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true` (recommended) | not required for correctness: all `DATETIME` values are converted in Java as UTC, so the session zone never changes stored instants |
| HikariCP `initializationFailTimeout=-1` | the pool registers even while MySQL is still starting (ADR 0010) |

Connection and statement behaviour:

- Ingest transactions: `READ COMMITTED`, autocommit off, row lock on `charger`, `recorded_at` from `UTC_TIMESTAMP(6)`.
  Autocommit and isolation are restored before the connection goes back to the pool.
- Deadlock (1213): the whole unit of work re-runs, up to 3 attempts in total; after that `TelemetryUnavailableException`.
- Lock-wait timeout (1205), statement timeout (5 s), connection failure: `TelemetryUnavailableException` with a
  5 s `Retry-After`, never retried by the store.
- Any other `SQLException` becomes an unchecked `StoreException` (REST answers `500`).

## Tests

- `*Test`: unit tests of the JDBC helpers.
- `*IT`: run by failsafe in `mvn verify` against a MySQL 8.4 Testcontainer that initialises from `db/init/001-schema.sql`.
  With Podman set `DOCKER_HOST` to the Podman socket and `TESTCONTAINERS_RYUK_DISABLED=true`.
