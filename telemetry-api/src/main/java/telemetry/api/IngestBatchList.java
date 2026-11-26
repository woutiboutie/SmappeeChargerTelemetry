package telemetry.api;

import java.util.List;

/**
 * Recent batches of one charger, newest first.
 *
 * @param chargerId the charger
 * @param items batches, newest first
 */
public record IngestBatchList(String chargerId, List<IngestBatch> items) {

    public IngestBatchList {
        Check.nonBlank(chargerId, "chargerId");
        items = Check.copy(items, "items");
    }
}
