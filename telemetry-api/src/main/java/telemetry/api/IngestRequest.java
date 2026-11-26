package telemetry.api;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * A push as handed from an ingest adapter to core, before any validation.
 *
 * <p>Values are JSON-model values with no data binding: {@code String}, {@code Boolean}, {@code Number}
 * (any subtype), {@code List}, {@code Map&lt;String, ?&gt;}, or {@code null} for JSON {@code null}. A missing key
 * is absent from the map. Core checks field presence and types per sample (ADR 0004, 0005) and parses the
 * {@code charger} object leniently (ADR 0013).
 *
 * @param chargerId the path id, already matched against the id pattern by the adapter
 * @param charger the {@code charger} object, or {@code null} if absent or not an object
 * @param samples the raw sample objects, in request order; may be empty only if core is to reject it
 */
public record IngestRequest(String chargerId, Map<String, Object> charger, List<Map<String, Object>> samples) {

    public IngestRequest {
        Check.nonBlank(chargerId, "chargerId");
        charger = charger == null ? null : Collections.unmodifiableMap(Map.copyOf(charger));
        samples = Check.copy(samples, "samples");
    }
}
