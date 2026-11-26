package telemetry.simulator;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.Collection;

/** JSON mapping for the push contract (ADR 0012) and for the local state files. */
final class Json {

    /** Mapper for the wire format and dead-letter lines: ISO-8601 dates as strings. */
    static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    /** Mapper for state.json: persists fields directly, so the state class needs no accessors. */
    static final ObjectMapper STATE_MAPPER = MAPPER.copy()
            .setVisibility(PropertyAccessor.ALL, JsonAutoDetect.Visibility.NONE)
            .setVisibility(PropertyAccessor.FIELD, JsonAutoDetect.Visibility.ANY)
            .setVisibility(PropertyAccessor.CREATOR, JsonAutoDetect.Visibility.ANY);

    private Json() {
    }

    /** One sample as it appears in the request: timestamp, sequence, energyWh and temperatureC when present. */
    static ObjectNode wireSample(Sample sample) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("timestamp", sample.timestamp().toString());
        node.put("sequence", sample.sequence());
        node.put("energyWh", sample.energyWh());
        if (sample.temperatureC() != null) {
            node.put("temperatureC", sample.temperatureC());
        }
        return node;
    }

    /**
     * The push body: {@code {"charger": {...}, "samples": [...]}}. A null rating is omitted, which is one of the
     * BAD_RATING variants.
     */
    static String requestBody(Integer ratedPowerW, String firmwareVersion, Collection<Sample> samples) {
        ObjectNode root = MAPPER.createObjectNode();
        ObjectNode charger = root.putObject("charger");
        if (ratedPowerW != null) {
            charger.put("ratedPowerW", ratedPowerW);
        }
        if (firmwareVersion != null) {
            charger.put("firmwareVersion", firmwareVersion);
        }
        ArrayNode array = root.putArray("samples");
        for (Sample sample : samples) {
            array.add(wireSample(sample));
        }
        return write(root);
    }

    static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialise " + value.getClass().getSimpleName(), e);
        }
    }
}
