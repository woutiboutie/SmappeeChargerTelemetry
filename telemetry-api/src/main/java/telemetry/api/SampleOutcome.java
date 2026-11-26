package telemetry.api;

/** Per-sample result of an ingest batch (ADR 0002). */
public enum SampleOutcome {
    /** New identity key: stored as a new revision. */
    CREATED,
    /** Same identity key and same normalised content already known: not stored, counted. */
    DUPLICATE,
    /** Same identity key with different content: not stored, first write kept, logged at WARN. */
    CONFLICT
}
