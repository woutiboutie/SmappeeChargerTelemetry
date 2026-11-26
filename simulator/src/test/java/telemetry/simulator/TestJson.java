package telemetry.simulator;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.UncheckedIOException;

final class TestJson {

    private TestJson() {
    }

    /** Parses a body that is known to be valid JSON. */
    static JsonNode parse(String body) {
        try {
            return Json.MAPPER.readTree(body);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Whether a body parses as JSON (used for the MALFORMED check). */
    static boolean isValidJson(String body) {
        try {
            Json.MAPPER.readTree(body);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
