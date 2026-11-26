# Architecture Decision Records

Each ADR records one decision: the context it was made in, what was decided, and what it costs.
Format: lightweight [Nygard](https://cognitect.com/blog/2011/11/15/documenting-architecture-decisions) style (see [`template.md`](template.md)).

Where a decision relies on answers Smappee gave to clarifying questions (email, November 2026), the ADR
says so under **Context** and marks them *Clarification*.

| #    | Title                                                                    | Status   |
|------|--------------------------------------------------------------------------|----------|
| 0001 | [Bitemporal, append-only revision model](0001-bitemporal-append-only-revisions.md) | Accepted |
| 0002 | [Source sequence and idempotent ingestion](0002-source-sequence-and-idempotency.md) | Accepted |
| 0003 | [Revision precedence: most recently received wins](0003-revision-precedence.md) | Accepted |
| 0004 | [Atomic batches and all-or-nothing rejection](0004-atomic-batches-and-rejection.md) | Accepted |
| 0005 | [Validation: reject structurally invalid data, flag implausible data](0005-validation-reject-vs-flag.md) | Accepted |
| 0006 | [Time handling: UTC, interval-start labels, snapping clock drift](0006-time-handling.md) | Accepted |
| 0007 | [Deriving energy consumption from the cumulative register](0007-energy-derivation.md) | Accepted |
| 0008 | [Definition of "latest reading"](0008-latest-reading-definition.md) | Accepted |
| 0009 | [OSGi bundle and service layout](0009-osgi-bundle-and-service-layout.md) | Accepted |
| 0010 | [Persistence: plain JDBC, init-script schema, per-charger locking](0010-persistence-and-concurrency.md) | Accepted |
| 0011 | [REST API conventions](0011-rest-api-conventions.md) | Accepted |
| 0012 | [Charger simulator: buffering, retry/backoff and messiness](0012-charger-simulator.md) | Accepted |
| 0013 | [Charger metadata (rated power) in every push](0013-charger-metadata-in-every-push.md) | Accepted |

See also the [architecture sketch](../architecture.md) and the
[2026-11-26 architecture review](../reviews/2026-11-26-architecture-review.md), which records what an adversarial
pass found and changed in these ADRs before implementation.
