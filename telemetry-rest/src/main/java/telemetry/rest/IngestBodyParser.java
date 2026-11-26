package telemetry.rest;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Turns a push body into the raw values {@code IngestRequest} expects (ADR 0004, 0005). Parsing is done on a JSON
 * tree, never by data binding, so one malformed sample cannot make the whole body unparseable: element shape is
 * judged by core, per sample, with an index (422).
 *
 * <p>Value types follow the {@code IngestRequest} javadoc: {@code String}, {@code Boolean}, {@code Integer},
 * {@code Long}, {@code BigInteger}, {@code BigDecimal}, {@code List}, insertion-ordered {@code Map} and
 * {@code null}.
 */
final class IngestBodyParser {

    /** The parts of a push that core needs: the lenient charger object (or null) and the raw samples. */
    record Parsed(Map<String, Object> charger, List<Object> samples) {
    }

    private IngestBodyParser() {
    }

    /**
     * @throws ProblemException {@code 400} when the body is not JSON, is not an object, or has no non-empty
     *     {@code samples} array
     */
    static Parsed parse(byte[] body) {
        JsonNode root;
        try {
            root = TelemetryJson.readTree(body);
        } catch (IOException e) {
            throw malformed("request body is not valid JSON");
        }
        if (root == null || root.isMissingNode()) {
            throw malformed("request body is empty; expected a JSON object with a samples array");
        }
        if (!root.isObject()) {
            throw malformed("request body must be a JSON object");
        }

        JsonNode samples = root.get("samples");
        if (samples == null) {
            throw malformed("samples is required");
        }
        if (!samples.isArray()) {
            throw malformed("samples must be a JSON array");
        }
        if (samples.isEmpty()) {
            throw malformed("samples must contain at least one sample");
        }

        JsonNode charger = root.get("charger");
        Map<String, Object> chargerValue = null;
        if (charger != null && charger.isObject()) {
            chargerValue = asMap(charger);
        }
        return new Parsed(chargerValue, asList(samples));
    }

    /** Converts a JSON value to the model {@code IngestRequest} documents. */
    static Object toValue(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isObject()) {
            return asMap(node);
        }
        if (node.isArray()) {
            return asList(node);
        }
        if (node.isTextual()) {
            return node.textValue();
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isNumber()) {
            return node.numberValue();
        }
        return node.asText();
    }

    private static Map<String, Object> asMap(JsonNode object) {
        Map<String, Object> map = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = object.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            map.put(field.getKey(), toValue(field.getValue()));
        }
        return map;
    }

    private static List<Object> asList(JsonNode array) {
        List<Object> list = new ArrayList<>(array.size());
        for (JsonNode element : array) {
            list.add(toValue(element));
        }
        return list;
    }

    private static ProblemException malformed(String detail) {
        return new ProblemException(400, ProblemType.MALFORMED_REQUEST, detail);
    }
}
