# 0009. OSGi bundle and service layout

- **Status:** Accepted
- **Date:** 2026-11-26

## Context

The API must run on Apache Felix as an OSGi bundle exposing REST (JAX-RS or HTTP whiteboard), with services
registered through proper component annotations and *"sensible bundle and service boundaries"*. The debrief
will ask about extensions such as a second telemetry source. Boundaries should make that a local change.

## Decision

**Runtime:** Apache Felix framework + Felix SCR (Declarative Services) + Felix Config Admin (with the
interpolation plugin for `$[env:…]`) + Felix HTTP Jetty + **Aries JAX-RS Whiteboard** + pax-jdbc-config with
pax-jdbc-pool-hikaricp + **pax-jdbc-mysql** (Connector/J doesn't register an OSGi `DataSourceFactory` by
itself, so without it pax-jdbc-config never creates the `DataSource`) + MySQL Connector/J.

Aries JAX-RS Whiteboard is built on `javax.servlet`/`javax.ws.rs`, so the Felix HTTP Jetty version must
still provide the `javax.servlet` HTTP Whiteboard. The `.bndrun` pins exact versions and the first build
step is to resolve the runtime and hit `/api/v1/health`, before any business code is written. This pairing
is the most likely place for the timebox to disappear, so it's checked first. The older `javax` Jetty lines
are end-of-life, which is acceptable for a case and a known item for production (see Consequences). Assembled with **bnd** (`bnd-maven-plugin` for bundles,
`bnd-export-maven-plugin` for an executable jar from a `.bndrun`), so the Docker image is just
`java -jar telemetry-app.jar`.

**Bundles** (Maven modules, one bundle each):

| Bundle | Contents | Exports | Depends on |
|---|---|---|---|
| `telemetry-api` | Immutable records (`Sample`, `Revision`, `Reading`, `EnergyReport`, `QualityFlag`, `IngestResult`), service interfaces `IngestService`, `ReadingQueryService`, `EnergyService`, `HealthCheck`, and the exceptions REST maps: `InvalidSamplesException` (422), `BatchTooLargeException` (413), `UnknownChargerException` (404), `TelemetryUnavailableException` (503) | `telemetry.api` | – |
| `telemetry-spi` | Storage SPI: `SampleStore` (with `inChargerTransaction(chargerId, work)`), `ChargerRegistry` | `telemetry.spi` | api |
| `telemetry-core` | DS components `IngestServiceImpl`, `ReadingQueryServiceImpl`, `EnergyServiceImpl`, plus pure classes `SampleValidator`, `PlausibilityChecker`, `EnergyCalculator`. Config PID `telemetry.validation` via `@Designate` (thresholds, rated-power range, `maxBatchSize`) | nothing (private) | api, spi |
| `telemetry-store-mysql` | DS components `JdbcSampleStore`, `JdbcChargerRegistry`, `DatabaseHealthCheck` (provides `HealthCheck`). `@Reference(target="(dataSourceName=telemetry)") DataSource` | nothing | spi |
| `telemetry-rest` | `@JaxrsResource` components `SampleIngestResource`, `ChargerResource`, `ReadingResource`, `EnergyResource`, `HealthResource`. `@JaxrsExtension` Jackson provider and `ExceptionMapper`s producing problem+json. `@JaxrsApplicationBase("api/v1")`. Config PID `telemetry.rest` (`maxBodyBytes`) | nothing | api |
| `telemetry-app` | `.bndrun`, configuration (`configurator` JSON), no code | – | all |

Dependencies always point inward: `rest → api ← core → spi ← store-mysql`. REST doesn't know there is a
database. Core doesn't know it's MySQL.

**Services and configuration:**
- All components use DS annotations (`@Component`, `@Reference`, `@Activate`, `@Modified`, `@Designate`), no
  Activators and no manual `ServiceTracker`s.
- Validation thresholds (including the rated-power sanity range) and `maxBatchSize` come from Config Admin
  (`telemetry.validation`, owned by core). `maxBatchSize` lives in core, not REST, because it's a rule every
  ingest adapter must respect; core throws `BatchTooLargeException`. REST only owns the transport limit
  `maxBodyBytes` (`telemetry.rest`). Changing either at runtime triggers `@Modified`, no restart needed.
- **Health without knowing the database.** `HealthCheck` is an api interface. Any bundle can register one;
  `HealthResource` references them all (`cardinality = MULTIPLE`, dynamic) and reports `503` if any is down.
  The MySQL store registers `DatabaseHealthCheck`. REST still has no dependency on the store.
- **Errors cross the boundary as api exceptions.** The store turns connection failures and lock-wait
  timeouts into `TelemetryUnavailableException` (it can, since spi depends on api). REST maps only api
  exception types, so it never sees an `SQLException`.
- The DataSource is a pax-jdbc factory configuration (`org.ops4j.datasource~telemetry`), with URL and
  credentials interpolated from container environment variables.
- Transactions: the store's `inChargerTransaction` opens a connection, sets `autoCommit=false` and
  `READ COMMITTED`, takes the charger lock and stamps `recorded_at` (ADR 0010), runs the core's unit of work,
  then commits, or rolls back on any exception. Core expresses *what* is atomic. The store owns *how*. The
  unit of work may be run more than once (deadlock retry), so it must not have side effects outside the
  transaction; core logs the batch result after `inChargerTransaction` returns.

## Consequences

- Business rules (validation, plausibility, energy maths) are plain Java in `telemetry-core`. Unit-testable
  without an OSGi container or a database.
- Swapping storage (e.g. a time-series DB) means a new `telemetry-store-*` bundle implementing the SPI.
  Nothing else changes.
- **Second telemetry source:** add a REST/MQTT adapter bundle calling `IngestService`. If the new source can
  report the same interval, add a `source_id` to the identity key (see architecture doc).
- REST resources are thin: parse, call the service, map the result. Error mapping lives in one place
  (exception mappers).
- More modules than a monolith bundle. That's deliberate, because the case explicitly evaluates boundaries.
- Aries JAX-RS Whiteboard is on `javax.ws.rs` (JAX-RS 2.1) and ties us to a `javax.servlet` HTTP stack.
  Moving to Jakarta REST is **not** just an import rename: Aries has no Jakarta version, so the whiteboard
  implementation changes too (OSGi Jakarta RESTful Web Services Whiteboard, e.g. the Eclipse OSGi Technology
  implementation) along with the HTTP service. The resource classes and DS annotations carry over with
  renamed imports; the runtime assembly is rebuilt.

## Alternatives considered

- **HTTP Whiteboard servlets.** Fewer dependencies, but we would hand-roll routing, content negotiation and
  error mapping that JAX-RS provides.
- **Single bundle.** Faster to build, but hides the boundaries the case asks us to show.
- **OSGi Transaction Control (Aries tx-control).** The spec-native answer for scoped transactions, but more
  runtime pieces to wire and debug. A small hand-written unit-of-work in the store is enough for one
  datasource.
- **JPA (Aries JPA + Hibernate/EclipseLink).** Bytecode weaving and classloading in OSGi cost time, and we gain
  nothing for append-only inserts plus a few window-function queries.
- **Felix FileInstall `.cfg` files.** Works too. The OSGi Configurator (JSON, inside the app bundle) keeps
  config versioned with the code and needs no mounted directory.
