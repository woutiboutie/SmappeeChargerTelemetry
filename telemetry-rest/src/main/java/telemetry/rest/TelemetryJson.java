package telemetry.rest;

import java.io.IOException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/**
 * The one JSON configuration of the REST adapter (ADR 0011): java.time as ISO-8601 with {@code Z}, never as
 * numeric timestamps, plain decimal notation for {@code BigDecimal}.
 *
 * <p>Requests are read as a JSON tree, not bound to classes (ADR 0004): see {@link #readTree(byte[])}.
 */
final class TelemetryJson {

    static final ObjectMapper MAPPER = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(SerializationFeature.WRITE_BIGDECIMAL_AS_PLAIN)
            .configure(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES, false)
            .build();

    /**
     * Tree reader with the value types {@code IngestRequest} documents: decimals as {@code BigDecimal}, integers
     * as {@code Integer}/{@code Long}/{@code BigInteger}, and no silent acceptance of trailing garbage.
     */
    private static final ObjectReader TREE_READER = MAPPER.readerFor(JsonNode.class)
            .with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private TelemetryJson() {
    }

    static JsonNode readTree(byte[] body) throws IOException {
        return TREE_READER.readTree(body);
    }

    static String write(Object value) throws JsonProcessingException {
        return MAPPER.writeValueAsString(value);
    }
}
