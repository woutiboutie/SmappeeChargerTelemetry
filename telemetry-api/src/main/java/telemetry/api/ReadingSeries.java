package telemetry.api;

import java.time.Instant;
import java.util.List;

/**
 * Belief series over a range (ADR 0001), ordered by interval ascending.
 *
 * @param chargerId the charger
 * @param from inclusive start label
 * @param to inclusive end label
 * @param asOf point in time the answer is valid for
 * @param items one reading per interval that has a belief as of {@code asOf}
 */
public record ReadingSeries(String chargerId, Instant from, Instant to, Instant asOf, List<Reading> items) {

    public ReadingSeries {
        Check.nonBlank(chargerId, "chargerId");
        Check.aligned(from, "from");
        Check.aligned(to, "to");
        Check.nonNull(asOf, "asOf");
        items = Check.copy(items, "items");
    }
}
