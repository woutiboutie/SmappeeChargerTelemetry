package telemetry.api;

import java.time.Instant;
import java.util.List;

/**
 * Result of a committed push (ADR 0004). Returned only after the transaction has committed.
 *
 * @param batchId identifier of the stored batch
 * @param recordedAt transaction time shared by the batch and its revisions
 * @param summary counters
 * @param samples per-sample outcome, in request order
 */
public record IngestResult(long batchId, Instant recordedAt, IngestCounts summary, List<SampleResult> samples) {

    public IngestResult {
        Check.positive(batchId, "batchId");
        Check.nonNull(recordedAt, "recordedAt");
        Check.nonNull(summary, "summary");
        samples = Check.copy(samples, "samples");
        if (samples.size() != summary.sampleCount()) {
            throw new IllegalArgumentException("samples must contain one entry per counted sample");
        }
    }
}
