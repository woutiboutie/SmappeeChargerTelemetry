package telemetry.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A push as handed from an ingest adapter to core, before any validation.
 *
 * <p>Values are JSON-model values with no data binding. The adapter (REST) parses the body with Jackson in
 * tree mode and {@code USE_BIG_DECIMAL_FOR_FLOATS} enabled, so the value types are:
 * <ul>
 *   <li>{@code String} for JSON strings,</li>
 *   <li>{@code Boolean} for JSON booleans,</li>
 *   <li>{@code Integer}, {@code Long} or {@code BigInteger} for JSON integers (a value that does not fit in a
 *       {@code long} stays a {@code BigInteger}, so core can report it as {@code INVALID_TYPE} or out of range),</li>
 *   <li>{@code BigDecimal} for JSON numbers with a fraction or exponent, so that core rounds exactly
 *       (ADR 0002, half-up to 2 decimals),</li>
 *   <li>{@code List} for JSON arrays and {@code Map&lt;String, Object&gt;} (insertion ordered) for JSON objects,</li>
 *   <li>{@code null} for JSON {@code null}.</li>
 * </ul>
 * A missing key is absent from its map. Core must accept any {@link Number} subtype.
 *
 * <p>Core validates each sample (ADR 0004, 0005) and reports every problem at once. A {@code samples} element that
 * is not a JSON object, including {@code null}, is reported as {@code INVALID_TYPE} with {@code field == null} at
 * that index; the REST adapter never rejects a batch on element shape by itself. The {@code charger} object is
 * parsed leniently (ADR 0013): a {@code null} here means the key was absent or was not a JSON object, and any
 * bad value inside it is treated as absent, never as a rejection.
 *
 * <p>The record copies its collections, and every nested {@code Map} and {@code List}, into unmodifiable
 * {@code LinkedHashMap}/{@code ArrayList} copies. {@code null} values and elements are allowed.
 *
 * @param chargerId the path id, already matched against the id pattern by the adapter
 * @param charger the {@code charger} object, or {@code null} if absent or not an object
 * @param samples the raw sample values, in request order; may be empty only if core is to reject it
 */
public record IngestRequest(String chargerId, Map<String, Object> charger, List<Object> samples) {

    public IngestRequest {
        Check.nonBlank(chargerId, "chargerId");
        charger = charger == null ? null : freezeMap(charger);
        samples = freezeList(Check.nonNull(samples, "samples"));
    }

    @SuppressWarnings("unchecked")
    private static Object freeze(Object value) {
        if (value instanceof Map<?, ?> map) {
            return freezeMap((Map<String, Object>) map);
        }
        if (value instanceof List<?> list) {
            return freezeList((List<Object>) list);
        }
        return value;
    }

    private static Map<String, Object> freezeMap(Map<String, Object> source) {
        var copy = new LinkedHashMap<String, Object>();
        for (var entry : source.entrySet()) {
            copy.put(entry.getKey(), freeze(entry.getValue()));
        }
        return Collections.unmodifiableMap(copy);
    }

    private static List<Object> freezeList(List<Object> source) {
        var copy = new ArrayList<Object>(source.size());
        for (Object element : source) {
            copy.add(freeze(element));
        }
        return Collections.unmodifiableList(copy);
    }
}
