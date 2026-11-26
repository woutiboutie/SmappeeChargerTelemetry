# Plan 1: Foundation (contracts first)

Run on 2026-11-26, 07:16–07:30, as a Claude Code workflow. It builds the Maven reactor and the complete, frozen
`telemetry-api` and `telemetry-spi` contracts that every later part works from (see [Plan 2](02-parts.md)).
The briefs below are the text the agents received, unchanged except that local paths are replaced.

## Setup

| | |
|---|---|
| Worktree | `.claude/worktrees/foundation`, branch `part/foundation` |
| Implementer | Haiku |
| Reviewer | Opus, read-only |
| Done when | the reviewer's own `mvn -B verify` passes and there are no blocker or major findings |
| Round cap | 5. A part that is not clean by then is not merged and is reported instead |
| Outcome | Clean after 2 rounds (one major in round 1: raw ingest input not copied safely). Merged as `adc2bfc` |

## Steps

1. **Implement.** Haiku builds the scope below in the worktree, makes `mvn -B verify` green and commits.
2. **Review.** Opus reviews the branch diff against `main` read-only, runs the build itself and returns findings
   graded blocker, major or minor.
3. **Repeat.** If anything blocks, Haiku gets the findings and fixes every blocker and major (minors where cheap).
   It may dispute a finding with a reason; the reviewer re-checks each earlier finding and accepts a dispute if the
   reasoning holds.
4. **Merge.** A merge agent checks that the worktree is clean and still at the reviewed commit, merges into `main`
   with `--no-ff` and a descriptive message, runs `mvn -B verify` on `main` and reports the test counts. No pushes,
   no fixes during the merge.

## Brief: context (given to every agent)

Project: "Charger Telemetry Explorer" — an OSGi (Apache Felix) backend that ingests EV-charger energy samples over REST into MySQL with a bitemporal append-only model, plus a Java charger simulator. It is currently docs only. The design is FIXED by these files (read them, they are the spec):

- docs/architecture.md (deployment, bundle/service diagram, ingest sequence, data model, read paths, failure table)
- docs/adr/0001..0013 (one decision each)
- docs/reviews/2026-11-26-architecture-review.md (pitfalls already found — do not reintroduce them)

The same docs exist inside the worktree under docs/.

## Brief: environment

```text
Environment: macOS, Java 21 (Temurin), Maven 3.9 (~/.m2 already populated, network available).
There is no docker CLI; Podman is running. For Testcontainers or docker-compose, export first:
  export DOCKER_HOST=unix://<podman-socket>
  export TESTCONTAINERS_RYUK_DISABLED=true
docker-compose is /opt/homebrew/bin/docker-compose.
```

## Brief: scope

YOUR PART: the FOUNDATION that every other part builds on. Other parts (telemetry-core, telemetry-store-mysql, telemetry-rest, telemetry-app/infrastructure, simulator) will be implemented LATER, in parallel, by separate agents in separate worktrees, each owning only its own module directory. So the contracts you define here must be complete enough that they never need to change each other's code.

Deliver, in the worktree `.claude/worktrees/foundation` (branch `part/foundation`):

1. Root multi-module Maven build: pom.xml, groupId "telemetry", version 0.1.0-SNAPSHOT, maven.compiler.release 21, UTF-8. Modules: telemetry-api, telemetry-spi, telemetry-core, telemetry-store-mysql, telemetry-rest, telemetry-app, simulator.
   - pluginManagement: bnd-maven-plugin (bnd 7.x, works on Java 21; bundles are built from bnd-maven-plugin + a bnd.bnd per module, ADR 0009), bnd-export-maven-plugin and bnd-resolver-maven-plugin (same bnd version), maven-surefire-plugin and maven-failsafe-plugin (recent 3.x; \*IT.java run by failsafe in "verify"), maven-jar-plugin configured to use the bnd-generated MANIFEST.
   - dependencyManagement pinning EVERY third-party artifact the later parts need, with versions you have verified actually resolve from Maven Central (run the build): OSGi annotations (org.osgi.service.component.annotations, org.osgi.service.metatype.annotations, org.osgi.service.jaxrs, org.osgi.annotation.bundle/versioning, osgi.core), javax.ws.rs-api 2.1.1, Jackson (databind, jsr310, and the javax JAX-RS provider com.fasterxml.jackson.jaxrs:jackson-jaxrs-json-provider), SLF4J API, JUnit 5, AssertJ, Mockito, Testcontainers (junit-jupiter + mysql), MySQL Connector/J, HikariCP. Runtime bundles (Felix framework, SCR, ConfigAdmin + interpolation plugin, Configurator, Felix HTTP Jetty javax line, Aries JAX-RS Whiteboard, pax-jdbc-config/pool-hikaricp/mysql, logging) may be left to the infrastructure part, but if you add them, verify they resolve.
2. telemetry-api (COMPLETE, exported package telemetry.api with package-info @Export + @Version): immutable records Sample (as validated/normalised by core), Revision, Reading, EnergyReport (with resets[], excluded[], coverage incl. \*Readings + complete — see ADR 0007), QualityFlag enum (every flag named in ADRs 0002/0005/0006/0013 and the architecture failure table), sample outcome enum (CREATED/DUPLICATE/CONFLICT), IngestResult (batchId, recordedAt, summary counts created/duplicate/conflict/flagged, per-sample outcome + flags), charger metadata types (ChargerInfo/ChargerMetadata as in ADR 0013 / GET /chargers fields), IngestBatch summary (for GET ingest-batches), a raw-input representation that lets an ingest adapter hand core the per-sample JSON-ish values without data binding (ADR 0004/0005 say REST parses to a JSON tree and core validates field types per sample — choose a representation that does NOT force telemetry-api to depend on Jackson, e.g. Map&lt;String,Object>/a small RawSample type), service interfaces IngestService, ReadingQueryService (latest, belief at interval [asOf], belief series range [asOf], history with limit + totalRevisions/truncated, charger list keyset-paginated + get, ingest batches with limit), EnergyService, HealthCheck, and exceptions InvalidSamplesException (422, carrying per-sample errors index/field/code/message and serverTime), BatchTooLargeException (413), UnknownChargerException (404), TelemetryUnavailableException (503, with retry-after hint), plus whatever 400-type request exception REST/core need (e.g. InvalidRequestException). Tier-1 error codes as an enum (NEGATIVE_ENERGY, FUTURE_TIMESTAMP, TIMESTAMP_TOO_OLD, missing/wrong-type field codes, ... per ADR 0005).
3. telemetry-spi (COMPLETE, exported package telemetry.spi, depends on api only): SampleStore with &lt;T> T inChargerTransaction(String chargerId, ChargerUnitOfWork&lt;T> work) per ADR 0009/0010 — the unit of work receives a transaction handle that offers exactly what the ingest flow in architecture.md §3 needs: the locked charger snapshot (registered rating, rated_power_changed_at, firmware, max_source_seq, max_seq_interval, last_push_at, and the stamped recorded_at), loading existing revision keys/content for the batch's intervals and the stored belief around the batch (neighbours needed by plausibility checks), inserting the ingest_batch row (returns id), batch-inserting CREATED revisions, updating the charger row. Must be documented as re-runnable (deadlock retry). Plus read-side query methods covering every row of architecture.md §5 (latest per ADR 0008 ordering, belief(charger, interval, asOf) per ADR 0001/0003, belief series over a range, history most-recent-N + total, ingest batches newest first, chargers keyset page, charger by id). ChargerRegistry as in ADR 0009. Javadoc on every SPI method stating semantics (ordering, inclusivity, asOf, null/empty behaviour) — the store implementer and the core implementer will work only from this.
4. Skeleton modules telemetry-core, telemetry-store-mysql, telemetry-rest, simulator: a pom.xml with the right dependencies (api/spi/etc. per ADR 0009 dependency direction rest→api←core→spi←store) and a bnd.bnd for bundles, a placeholder package-info, no business code. telemetry-app: a pom-packaged (or bnd-export) skeleton with no runtime yet — the infrastructure part fills it. simulator is a plain jar (not a bundle), depends on Jackson only.
5. .gitignore: add .claude/worktrees/ (keep existing entries).
6. A short README.md at repo root: what it is, how to build/test (mvn -B verify), Podman env hint for integration tests, links to docs/. Keep it short; the infrastructure part extends it.
7. Unit tests for any logic in api types (compact-constructor validation, immutability/defensive copies, enum completeness where meaningful). mvn -B verify must be green from the repo root.

Conventions: Java packages telemetry.api, telemetry.spi, telemetry.core, telemetry.store.mysql, telemetry.rest, telemetry.simulator. java.time.Instant for all instants (UTC). Energy as long Wh, temperature as BigDecimal (scale 2, matching DECIMAL(6,2)). No Lombok. Keep it idiomatic and small; don't add speculative abstractions beyond what the ADRs need.

## Implementer instructions

- Work only inside the worktree; never touch the main checkout, never switch branches, never push.
- When done, run `mvn -B verify` from the worktree root, make it green, and commit with conventional-commit messages.
- From round 2: fix every blocker and major finding, minor ones where cheap. If a finding is wrong, don't change the
  code; explain why in the summary.
- Report: a summary (including, per finding, fixed or disputed with the reason), the head commit, the build command
  and whether it passed.

## Reviewer instructions

"A less capable model implemented this; be rigorous and adversarial, but only flag things that matter."

Review read-only (running the build is fine), using `git log --stat main..HEAD` and `git diff main...HEAD`. Run
`mvn -B verify` yourself; don't trust the implementer's claim. Review for:

- **Faithfulness to the ADRs/architecture:** does the api+spi contract let core implement the full ingest flow
  (architecture §3, ADRs 0002/0004/0005/0006/0013), let the store implement every query in §5 and the transaction
  semantics of ADR 0010, and let REST produce every response shape of ADR 0011, without anyone needing to change
  api/spi later? Missing methods, wrong types, missing flags/codes/exceptions are major.
- **Build correctness:** versions really resolve, bnd generates correct manifests (check `Export-Package` of the api
  and spi jars), Java 21 compatibility, surefire/failsafe wiring, module dependency directions per ADR 0009.
- **Code quality:** immutability, null handling, javadoc semantics on the SPI, meaningful tests.

Severity: **blocker** = build or tests fail, or the contract can't support a required flow; **major** = bug, ADR
violation, or a gap a later part will hit; **minor** = style or nice-to-have. Don't escalate preferences. Report:
the reviewed commit, the build command and result, the findings (severity, file, issue, suggested fix) and a
one-paragraph verdict.
