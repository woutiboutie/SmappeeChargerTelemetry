package telemetry.api;

import java.time.Instant;

/**
 * Belief for one interval as of a point in time (ADR 0001). {@code reading} is {@code null} when the charger is
 * known but nothing was stored for that interval as of {@code asOf}.
 *
 * @param chargerId the charger
 * @param asOf the point in time the answer is valid for
 * @param reading the belief, or {@code null}
 */
public record ReadingAt(String chargerId, Instant asOf, Reading reading) {

    public ReadingAt {
        Check.nonBlank(chargerId, "chargerId");
        Check.nonNull(asOf, "asOf");
    }
}
