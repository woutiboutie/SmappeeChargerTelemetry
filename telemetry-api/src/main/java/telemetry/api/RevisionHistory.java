package telemetry.api;

import java.time.Instant;
import java.util.List;

/**
 * Revision history of one interval (ADR 0011). {@code items} holds the most recent revisions, oldest first.
 *
 * @param chargerId the charger
 * @param intervalStart the interval
 * @param items most recent revisions, oldest first
 * @param totalRevisions number of revisions stored for the interval
 * @param truncated true when {@code totalRevisions} is greater than {@code items.size()}
 */
public record RevisionHistory(String chargerId, Instant intervalStart, List<Revision> items,
                              long totalRevisions, boolean truncated) {

    public RevisionHistory {
        Check.nonBlank(chargerId, "chargerId");
        Check.aligned(intervalStart, "intervalStart");
        items = Check.copy(items, "items");
        Check.nonNegative(totalRevisions, "totalRevisions");
        if (truncated != (totalRevisions > items.size())) {
            throw new IllegalArgumentException("truncated must be true exactly when totalRevisions > items.size()");
        }
    }
}
