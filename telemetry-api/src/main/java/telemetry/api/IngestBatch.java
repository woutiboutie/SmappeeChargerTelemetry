package telemetry.api;

import java.time.Instant;

/**
 * Summary of one committed push (ADR 0002), as listed by {@code GET /chargers/{id}/ingest-batches}.
 *
 * @param batchId identifier of the batch
 * @param receivedAt transaction time of the batch
 * @param counts the batch counters
 */
public record IngestBatch(long batchId, Instant receivedAt, IngestCounts counts) {

    public IngestBatch {
        Check.positive(batchId, "batchId");
        Check.nonNull(receivedAt, "receivedAt");
        Check.nonNull(counts, "counts");
    }
}
