# Plan 2: Parts in parallel, then end-to-end

Run on 2026-11-26, 07:30–08:32, as a Claude Code workflow, after [Plan 1](01-foundation.md) put the frozen
contracts on `main`. Five parts are built at the same time, each in its own worktree with the same implement →
review loop. Infra finishes last with an end-to-end stage against the real compose stack. The briefs below are the
text the agents received, unchanged except that local paths are replaced.

## Setup

| | |
|---|---|
| Worktrees | `.claude/worktrees/<part>`, branch `part/<part>`, one per part |
| Implementer | Haiku |
| Reviewer | Opus, read-only |
| Done when | the reviewer's own verification passes and there are no blocker or major findings |
| Round cap | 6 per loop |
| Merges | one at a time, each after pulling `main` into the branch and a full `mvn -B verify` |

| Part | Owns | Rounds | First review found | Merge |
|---|---|---|---|---|
| core | `telemetry-core` | 2 | 2 majors, including a slowdown from extreme decimal input | `b69c600` |
| store | `telemetry-store-mysql` + `db/init` | 2 | 1 major: `recorded_at` clamp when the database clock steps back | `4bffacc` |
| rest | `telemetry-rest` | 2 | 3 blockers/majors, including resources not wired to the JAX-RS application | `b245ff2` |
| simulator | `simulator/` | 2 | 2 majors, including retried batches not staying byte-identical | `f191fe4` |
| infra | `telemetry-app`, Dockerfiles, compose, README, scripts | 3 + 1 | Stage A: 5 blockers/majors. Stage B: the duplicate-bundle 404 | `d0d3475` |

## Steps

1. **Core, store, rest and simulator** each run the loop from Plan 1 (Haiku implements, Opus reviews, repeat until
   clean). A clean part is queued for merging.
2. **Infra stage A** runs at the same time: the Felix runtime, Dockerfiles, compose, README and smoke script. Its
   reviewer also starts the exported `telemetry-app.jar` for about 15 seconds and checks the log, and validates the
   compose file.
3. **Merge, one at a time.** The merge agent checks the branch is still at the reviewed commit, merges `main` into
   the branch, resolves conflicts keeping both sides' intent, and runs `mvn -B verify` with the MySQL integration
   tests. If the build fails for a merge reason it fixes that minimally; for a deeper integration reason it stops
   and does not merge. Otherwise it merges into `main` with `--no-ff` and a summary message. No pushes.
4. **Infra stage B.** Once the other four parts are merged, `main` is merged into `part/infra` and a second loop
   runs end to end: build, `docker compose up --build`, wait for the chargers to backfill, check every endpoint
   against ADR 0011, read the container logs, run `scripts/smoke.sh`, and always finish with `docker compose down -v`.
   In this stage the implementer may fix integration bugs in any module.
5. Infra merges last.

## Brief: context (given to every agent)

Project: "Charger Telemetry Explorer" — an OSGi (Apache Felix) backend that ingests EV-charger energy samples over REST into MySQL with a bitemporal append-only model, plus a Java charger simulator. The design is FIXED by (read the ones relevant to your part; they are the spec):

- docs/architecture.md (deployment, bundles/services, ingest sequence §3, data model §4 incl. worked example, read paths §5, simulator state machine §6, failure table §7)
- docs/adr/0001..0013
- docs/reviews/2026-11-26-architecture-review.md (pitfalls already found — do not reintroduce them)

The foundation is already on main: root pom.xml (dependencyManagement, bnd plugins), the COMPLETE contracts telemetry-api (package telemetry.api) and telemetry-spi (package telemetry.spi) with javadoc stating semantics, and skeleton modules. The api/spi javadoc is the contract between parts: read it carefully and follow it.
Parts are built in parallel by separate agents in separate worktrees: core (telemetry-core), store (telemetry-store-mysql + db/init), rest (telemetry-rest), simulator (simulator/), infra (telemetry-app, Dockerfiles, docker-compose.yml, README, scripts).
OWNERSHIP RULES: change only files your part owns. telemetry-api and telemetry-spi are FROZEN — do not edit them; if you hit a genuine contract gap, work around it inside your module if possible and report it in your summary prefixed "CONTRACT ISSUE:". You may add properties / dependencyManagement / pluginManagement entries to the root pom.xml if you need a new library or plugin (keep those edits minimal and additive). Do not edit README.md at the root (infra owns it); a module-level README is fine.

## Brief: environment

```text
Environment: macOS, Java 21 (Temurin), Maven 3.9 (~/.m2 populated, network available).
There is no docker CLI; Podman is running. For Testcontainers or docker-compose, export first in the same shell command:
  export DOCKER_HOST=unix://<podman-socket>
  export TESTCONTAINERS_RYUK_DISABLED=true
docker-compose is /opt/homebrew/bin/docker-compose (talks to Podman through DOCKER_HOST). Other agents run Maven builds in parallel in other worktrees; that's fine.
```

## Brief: core

YOUR PART: telemetry-core (bundle, private package telemetry.core). ADRs 0001-0009 and 0013 are the spec; architecture §3, §4, §7.

- DS components (@Component, @Reference, @Activate/@Modified, @Designate) IngestServiceImpl, ReadingQueryServiceImpl, EnergyServiceImpl implementing the api services, using the spi SampleStore/ChargerRegistry. Config PID telemetry.validation (metatype @ObjectClassDefinition): Tier-1/Tier-2 thresholds, rated-power sanity range (1 kW..350 kW), temperature range (-40..90), future-skew (300 s), too-old bound (90 days), maxBatchSize (500 default unless ADRs say otherwise); @Modified applies changes without restart.
- Pure classes (no OSGi, no DB): SampleValidator (field presence/types from the raw input per the api IngestRequest javadoc, Tier-1 hard rules → all errors collected with index/field/code), time snapping to 5-min intervals + CLOCK_DRIFT (ADR 0006), PlausibilityChecker (Tier-2 flags: register decrease, implausible jump using the effective rating, temperature, missing temperature, sequence reset, rating invalid/changed — evaluated against stored belief merged with the batch, ADR 0005), effective rating (ADR 0013), classification CREATED/DUPLICATE/CONFLICT including repeats within the same batch and comparison after normalising to storage precision (ADR 0002), EnergyCalculator (ADR 0007: baseline + one-reading look-ahead, resets[], excluded[], coverage, never over-reports beyond the documented bound).
- Ingest: batch count > maxBatchSize → BatchTooLargeException; any invalid sample → InvalidSamplesException with ALL errors and serverTime, nothing stored; otherwise run the unit of work in SampleStore.inChargerTransaction exactly as the spi javadoc says — re-runnable, no side effects outside the transaction; log the batch summary only after it returns; WARN log on CONFLICT.
- Query services: parameter validation per ADR 0011 if the api javadoc assigns it to core (5-min alignment, from&lt;=to, range &lt;= 31 days, asOf not in future, limit bounds), UnknownChargerException for unknown chargers, composite read ordering + clamping as documented in the spi javadoc.
- Tests: thorough JUnit 5 unit tests with an in-memory fake SampleStore/ChargerRegistry in src/test (honouring the spi semantics). Must include the architecture §4 worked example end to end (duplicates on replay, correction, asOf answers, energy 2 900 Wh both today and as of day 1), in-batch duplicate, conflict, every Tier-1 code, every Tier-2 flag, sequence reset, rating rules, energy resets/exclusions, re-run of the unit of work producing identical results.

## Brief: store

YOUR PART: telemetry-store-mysql (bundle, private package telemetry.store.mysql) AND db/init/001-schema.sql. ADRs 0001, 0002, 0003, 0006, 0008, 0010 are the spec; architecture §3, §4, §5, §7.

- db/init/001-schema.sql: charger, ingest_batch, sample_revision exactly per the data model (ascii_bin charger ids, DATETIME(6) where recorded/received times need µs, temperature DECIMAL(6,2), quality_flags SET with every telemetry.api.QualityFlag value, unique key (charger_id, interval_start, source_seq), FKs, indexes that serve every query in §5 incl. belief (charger_id, interval_start, recorded_at, source_seq) and latest (charger_id, recorded_at, interval_start, source_seq)). utf8mb4, InnoDB.
- DS components JdbcSampleStore (SampleStore), JdbcChargerRegistry (ChargerRegistry), DatabaseHealthCheck (api HealthCheck), all with @Reference(target="(dataSourceName=telemetry)") DataSource. Plain JDBC PreparedStatements, batch inserts.
- inChargerTransaction exactly per ADR 0010 and the spi javadoc: READ COMMITTED + autoCommit=false (restore both before returning the connection), register-if-new upsert, SELECT ... FOR UPDATE, recorded_at = GREATEST(UTC_TIMESTAMP(6), last_push_at + 1µs) from the DB clock, queryTimeout 5 s per statement, deadlock 1213 → re-run whole unit of work up to 3 attempts total, lock-wait timeout 1205 → TelemetryUnavailableException with Retry-After and NO retry, connection failures → TelemetryUnavailableException, any exception → rollback. Never let SQLException escape.
- Every read query from §5 / the spi: latest (ADR 0008 ordering), belief at interval asOf (max (recorded_at, source_seq) with recorded_at &lt;= asOf), belief series over a range (window function or equivalent, one row per interval), history most-recent-N presented oldest-first + count, ingest batches newest first with limit, chargers keyset page, charger by id. Correct Instant &lt;-> DATETIME(6) UTC conversion regardless of JVM default time zone (test with a non-UTC default TZ).
- Tests: integration tests (\*IT.java, run by failsafe in mvn verify) with Testcontainers mysql:8.4 initialised from db/init/001-schema.sql, actually executed against Podman (see ENV; check the failsafe report shows them RUN, not skipped). Cover: the §4 worked example (belief now vs asOf, history, batch counters), unique key, rollback on exception leaves nothing, recorded_at monotonic per charger, two concurrent transactions on the same charger serialise, lock-wait timeout → TelemetryUnavailableException quickly (set a short lock wait in the test if needed), unit of work re-run on deadlock (may simulate), TZ independence, case-sensitive ids, all read queries incl. limits/truncation and keyset pagination. Plain unit tests where useful.

## Brief: rest

YOUR PART: telemetry-rest (bundle, private package telemetry.rest). ADRs 0004, 0009, 0011 are the spec (plus 0001/0007/0008/0013 for response contents); architecture §3, §5, §7.

- JAX-RS whiteboard (Aries, javax.ws.rs 2.1, org.osgi.service.jaxrs annotations): a JAX-RS Application component with @JaxrsApplicationBase("api/v1") and resources/extensions selecting it (@JaxrsApplicationSelect) — or an equivalent whiteboard-correct way to serve everything under /api/v1. Resources as @Component @JaxrsResource: SampleIngestResource, ChargerResource, ReadingResource, EnergyResource, HealthResource (references ALL api HealthCheck services, cardinality MULTIPLE, dynamic/greedy; 503 if any is down; the compose healthcheck uses it). @JaxrsExtension Jackson provider (java.time as ISO-8601 Z, no timestamps, camelCase) and ExceptionMappers producing RFC 9457 application/problem+json for every api exception, JAX-RS WebApplicationExceptions/NotFound, malformed JSON, and a catch-all 500 with a correlation id (logged with the stack trace; never in the body). 503 sets Retry-After.
- Ingest endpoint POST /chargers/{chargerId}/samples: content type check (415), chargerId pattern ^[A-Za-z0-9._-]{1,64}$ (400 on ingest, 404 on reads), body size limit maxBodyBytes from config PID telemetry.rest (@Designate, @Modified) enforced while reading the stream (413), parse to a JSON tree (NOT data binding) and convert to the api raw-input type exactly as its javadoc requires (BigDecimal for decimals, Long/BigInteger for integers, nulls preserved, non-object elements preserved), 400 for not-JSON / no or empty samples array / wrong top-level type, then call IngestService and map the IngestResult to the 200 response shape of architecture §3.
- Read endpoints exactly as the ADR 0011 table: paths, query params (ISO-8601 with offset; reject the "+ became space" case with the exact explanatory 400 detail; asOf default now and echoed; limits), wrapped response shapes ({chargerId, asOf, items|reading ...}), "reading": null for known-but-no-data. Follow the api javadoc for which layer validates what; don't duplicate core's rules unless the javadoc puts them in REST.
- Tests: unit tests of resources with mocked services (Mockito) and of mappers; JSON shape tests via the same ObjectMapper configuration the provider uses (assert exact field names/structure against ADR 0011 examples). If cheap, an in-process HTTP test using a test-scoped JAX-RS runtime (e.g. Apache CXF JAXRSServerFactoryBean with the local or Jetty transport) exercising real request parsing, problem+json and status codes.

## Brief: simulator

YOUR PART: the charger simulator in simulator/ (plain Java 21 application, package telemetry.simulator, NOT an OSGi bundle; java.net.http.HttpClient + Jackson, no framework). ADR 0012 is the spec (plus 0002, 0004, 0006, 0013 for the contract), architecture §6.

- Config entirely from env vars (CHARGER_ID, INGEST_URL, PROFILE clean|flaky|garbage, RATED_POWER_W, FIRMWARE_VERSION, PUSH_INTERVAL, PUSH_OFFSET, BACKFILL_HOURS, BUFFER_MAX_SAMPLES, MAX_BATCH_SIZE, RETRY_BASE, RETRY_MAX, POISON_THRESHOLD, STATE_DIR default /var/lib/charger, per-fault probability overrides), with the ADR defaults.
- Backfill only on empty state; resume from persisted state otherwise, generating slept-through intervals. Samples on the fixed 5-min grid; push every PUSH_INTERVAL + persisted PUSH_OFFSET. Monotonic sequence. Bounded FIFO with drop-oldest + log. state.json (sequence, buffer, register, last interval, offset, session state, ack ring of ~20) written atomically (temp file, fsync, rename), write-ahead before first send; dead-letter.jsonl.
- Flush/response handling exactly per architecture §6 / ADRs 0004+0012: 200 ack, 413 halve batch (single sample → dead-letter), 422 dead-letter only the listed indices and resend the rest, 400/415 dead-letter batch, 503/timeout/refused/500 → full-jitter backoff random(0, min(RETRY_MAX, RETRY_BASE·2^n)), unlimited; POISON_THRESHOLD consecutive 500s on the same batch → bisect; single poison sample → dead-letter + ERROR log.
- Realistic charging sessions (idle → ramp → plateau near rated power → taper) and every fault in the ADR 0012 table, profiles clean/flaky/garbage as described; MALFORMED is an extra request built from a copy, never the buffer.
- Packaging: an executable jar (e.g. maven-shade-plugin or assembly, main class in manifest) at a predictable path (simulator/target/simulator.jar) for infra's Dockerfile. Infra writes the Dockerfiles; you don't.
- Tests: JUnit 5 with an injectable clock and random, and a fake HTTP server (com.sun.net.httpserver.HttpServer) in tests: backoff maths, every response code path, bisect, 413 halving, 422 index handling, buffer bound, persistence round-trip + crash-safe write, backfill vs resume (no re-backfill), sequence monotonic across restart, offset persisted, fault generation per profile, MALFORMED never touching buffered samples.

## Brief: infra, stage A

YOUR PART (stage A, while other parts are still being built in parallel): infrastructure. ADR 0009 (runtime), 0010 (DB/pool/healthcheck), 0012 (compose wiring), architecture §1.

- telemetry-app: a .bndrun for an executable Felix jar (bnd-export-maven-plugin → telemetry-app.jar, java -jar) with Apache Felix framework, Felix SCR, Felix ConfigAdmin + interpolation plugin ($[env:...]), OSGi Configurator, Felix HTTP Jetty on the javax servlet line compatible with Aries JAX-RS Whiteboard (javax.ws.rs 2.1), Aries JAX-RS Whiteboard, Jackson bundles incl. jackson-jaxrs-json-provider + jsr310, pax-jdbc-config + pax-jdbc-pool-hikaricp + pax-jdbc-mysql + MySQL Connector/J + HikariCP, an SLF4J binding / log setup that prints to stdout, Felix log/OSGi log service as needed, plus all project bundles (telemetry-api, -spi, -core, -store-mysql, -rest). Pin exact versions; use bnd-resolver-maven-plugin (or resolve during export) so -runbundles are recomputed from the actual bundles' requirements at build time — the project bundles are skeletons on your branch now and will gain real requirements when the other parts merge. Port 8080.
- Configuration via the Configurator JSON inside the app (versioned with code): telemetry.validation and telemetry.rest defaults, the pax-jdbc factory config org.ops4j.datasource~telemetry (dataSourceName=telemetry, osgi.jdbc.driver.name for MySQL, URL/user/password from $[env:...] with sensible defaults, HikariCP pool settings incl. initializationFailTimeout=-1, JDBC URL props sessionVariables=innodb_lock_wait_timeout=5, rewriteBatchedStatements=true, connectionTimeZone=UTC or equivalent, useSSL/allowPublicKeyRetrieval for the local compose DB).
- Dockerfiles (multi-stage: maven:3.9 + JDK 21 build of the whole reactor → eclipse-temurin:21-jre runtime): backend (java -jar telemetry-app.jar) and simulator (java -jar simulator.jar from simulator/target/simulator.jar — the simulator part produces it; on your branch it may not exist yet, so make the Dockerfile right per that contract). A .dockerignore.
- docker-compose.yml exactly per architecture §1 and ADR 0012: mysql:8.4 (db/init mounted to /docker-entrypoint-initdb.d — the store part writes db/init/001-schema.sql, don't write it), TCP healthcheck mysqladmin ping -h 127.0.0.1, mysql-data volume; backend depends_on mysql service_healthy, healthcheck on /api/v1/health, port 8080; charger-001 clean 22 kW, charger-002 flaky 11 kW, charger-003 garbage 22 kW, each with its own named state volume, no depends_on on the backend; credentials via env with defaults.
- README.md (root, you own it): extend with quick start (docker compose up; Podman note), curl examples per ADR 0011 using Z instants or --data-urlencode, outage demo from ADR 0012, how to run tests.
- scripts/smoke.sh: given a base URL, waits for /api/v1/health, then exercises the API (ingest a valid batch, a replay → DUPLICATE, a 422, a 400, latest, reading at interval, history, energy, ingest-batches, chargers list) and checks status codes / key fields with curl + jq-free shell (or python3 -I if needed); exits non-zero on any mismatch. In stage A it can't pass yet (no endpoints); it must be correct per ADR 0011 and the api javadoc.
- Verification for stage A: mvn -B verify green from the root; the exported telemetry-app.jar resolves and starts (run it for ~15 s with java -jar, no DB needed: check the log shows the framework, SCR, Jetty on 8080 and the JAX-RS whiteboard starting, and no unresolved-bundle errors), then stop it. docker-compose config validates. Building the images is optional in stage A.

## Brief: infra, stage B (end-to-end integration)

YOUR PART (stage B, END-TO-END INTEGRATION): all other parts (core, store, rest, simulator) have now been merged into main, and main has been merged into your branch part/infra. Your job is to make the whole system work end to end, fixing integration bugs wherever they are (you MAY now edit any module, including db/init; but telemetry-api/telemetry-spi only if truly unavoidable, minimal and noted). Spec: docs/architecture.md and all ADRs.
Goals, in order:

1. mvn -B verify green from the root, including the store's Testcontainers ITs (see ENV).
2. The bndrun resolves with the real bundles; java -jar telemetry-app.jar starts and every DS component is satisfied (check with the log / a gogo or webconsole-free check: e.g. curl /api/v1/health returns 503 without a DB and the JSON shape is right).
3. docker-compose build && docker-compose up -d (with DOCKER_HOST exported): mysql healthy, backend healthy, three chargers backfilling. Within a couple of minutes GET /api/v1/chargers lists charger-001..003, readings/latest, history, energy and ingest-batches return sensible data per ADR 0011; charger-003 produces flags/422/400 as ADR 0012 expects (check docker-compose logs).
4. scripts/smoke.sh against http://localhost:8080 passes.
5. Always finish with docker-compose down -v so nothing is left running. Update README if commands changed.

Fix root causes, not symptoms; add or adjust tests in the module where a bug was. Report what you fixed per module.

## Implementer instructions

As in Plan 1: work only in the part's worktree, never touch the main checkout, never switch branches, never push.
Make `mvn -B verify` green (with the Podman exports when integration tests or compose are involved), commit with
conventional-commit messages. From round 2, fix every blocker and major finding, or dispute it with a reason.
Report contract gaps as `CONTRACT ISSUE:` instead of editing `telemetry-api` or `telemetry-spi`.

## Reviewer instructions

"A less capable model implemented this; be rigorous and adversarial, but flag only what matters."

Review read-only in the part's worktree and run the verification yourself. Review for:

- **Faithfulness** to the ADRs, the architecture and the api/spi javadoc. Wrong semantics, missing behaviour and
  pitfalls from the architecture review coming back are major.
- **Correctness:** concurrency, time zones, off-by-one on ranges, null handling, resource leaks.
- **OSGi correctness:** DS annotations, references, config PIDs, bnd imports and exports. Inspect the built jar's
  `MANIFEST.MF` and `OSGI-INF`.
- **Ownership:** edits outside the part's files, or to the frozen api/spi, are major.
- **Tests** that are meaningful and actually run. Check the surefire/failsafe reports: skipped integration tests
  count as not run.

Severity as in Plan 1. In later rounds, check each earlier finding is resolved, accept a dispute if the reasoning is
right, and don't invent new nitpicks, but do report genuine new problems.
