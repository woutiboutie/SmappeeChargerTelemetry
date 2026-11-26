package telemetry.api;

import java.time.Instant;

/**
 * Response of {@code GET /chargers/{id}/readings/latest} (ADR 0008).
 *
 * @param chargerId the charger
 * @param lastPushAt recordedAt of the charger's most recent committed batch, including duplicate-only pushes
 * @param reading current belief of the newest interval of the most recent storing push, or {@code null}
 * @param revisionCount number of revisions stored for that interval (0 when {@code reading} is null)
 */
public record LatestReading(String chargerId, Instant lastPushAt, Reading reading, int revisionCount) {

    public LatestReading {
        Check.nonBlank(chargerId, "chargerId");
        Check.nonNegative(revisionCount, "revisionCount");
        if (reading == null && revisionCount != 0) {
            throw new IllegalArgumentException("revisionCount must be 0 when there is no reading");
        }
    }
}
