package telemetry.rest;

import com.fasterxml.jackson.databind.JsonNode;

/** Test helpers: turn a response entity or a serialised body into a JSON tree. */
final class JsonSupport {

    private JsonSupport() {
    }

    static JsonNode json(Object entity) throws Exception {
        String text = entity instanceof String s ? s : TelemetryJson.write(entity);
        return TelemetryJson.MAPPER.readTree(text);
    }

    static java.util.Set<String> fieldNames(JsonNode node) {
        java.util.Set<String> names = new java.util.TreeSet<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
