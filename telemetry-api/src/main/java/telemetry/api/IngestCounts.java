package telemetry.api;

/**
 * Per-batch counters (ADR 0002). Invariant: {@code created + duplicate + conflict == sampleCount}.
 *
 * @param sampleCount samples in the request
 * @param created samples stored as new revisions
 * @param duplicate samples recognised as replays
 * @param conflict samples whose key was known with different content
 * @param flagged created samples that carry at least one quality flag
 */
public record IngestCounts(int sampleCount, int created, int duplicate, int conflict, int flagged) {

    public IngestCounts {
        Check.nonNegative(sampleCount, "sampleCount");
        Check.nonNegative(created, "created");
        Check.nonNegative(duplicate, "duplicate");
        Check.nonNegative(conflict, "conflict");
        Check.nonNegative(flagged, "flagged");
        if ((long) created + duplicate + conflict != sampleCount) {
            throw new IllegalArgumentException("created + duplicate + conflict must equal sampleCount");
        }
        if (flagged > created) {
            throw new IllegalArgumentException("flagged cannot exceed created");
        }
    }
}
