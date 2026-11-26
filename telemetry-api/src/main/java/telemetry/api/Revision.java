package telemetry.api;

import java.time.Instant;
import java.util.Set;

/**
 * One immutable stored revision of a sample (ADR 0001). Rows are never updated or deleted.
 *
 * @param chargerId charger the sample belongs to
 * @param batchId ingest batch that created this revision
 * @param recordedAt transaction time, one value per batch, stamped under the charger lock (ADR 0006)
 * @param ratedPowerW effective rating used for this push, or {@code null} if none was known (ADR 0013)
 * @param flags quality flags evaluated at ingestion
 * @param sample the measurement itself
 */
public record Revision(String chargerId, long batchId, Instant recordedAt, Integer ratedPowerW,
                       Set<QualityFlag> flags, Sample sample) {

    public Revision {
        Check.nonBlank(chargerId, "chargerId");
        Check.positive(batchId, "batchId");
        Check.nonNull(recordedAt, "recordedAt");
        if (ratedPowerW != null && ratedPowerW <= 0) {
            throw new IllegalArgumentException("ratedPowerW must be > 0 when present: " + ratedPowerW);
        }
        flags = Check.flags(flags);
        Check.nonNull(sample, "sample");
    }

    /** Identity key of the revision (ADR 0002): charger, interval and source sequence. */
    public Instant intervalStart() {
        return sample.intervalStart();
    }
}
