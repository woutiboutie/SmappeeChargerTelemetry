package telemetry.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class IngestBodyParserTest {

    private static IngestBodyParser.Parsed parse(String json) {
        return IngestBodyParser.parse(json.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void convertsValuesToTheTypesIngestRequestDocuments() {
        var parsed = parse("""
                {"charger":{"ratedPowerW":22000,"firmwareVersion":"2.4.1"},
                 "samples":[{"timestamp":"2026-11-26T14:00:02Z","sequence":18234,"energyWh":1564630,
                             "temperatureC":31.5,"big":3000000000,"huge":99999999999999999999,
                             "flag":true,"nothing":null,"nested":{"a":[1,"x"]}}]}
                """);

        Map<String, Object> charger = parsed.charger();
        assertThat(charger.get("ratedPowerW")).isEqualTo(22000);
        assertThat(charger.get("firmwareVersion")).isEqualTo("2.4.1");

        Map<?, ?> sample = (Map<?, ?>) parsed.samples().get(0);
        assertThat(sample.get("timestamp")).isEqualTo("2026-11-26T14:00:02Z");
        assertThat(sample.get("sequence")).isEqualTo(18234);
        assertThat(sample.get("big")).isEqualTo(3000000000L);
        assertThat(sample.get("huge")).isEqualTo(new BigInteger("99999999999999999999"));
        assertThat(sample.get("temperatureC")).isEqualTo(new BigDecimal("31.5"));
        assertThat(sample.get("flag")).isEqualTo(true);
        assertThat(sample.containsKey("nothing")).isTrue();
        assertThat(sample.get("nothing")).isNull();
        assertThat(sample.get("nested")).isEqualTo(Map.of("a", List.of(1, "x")));
    }

    @Test
    void decimalsKeepTheirScaleSoCoreCanRoundExactly() {
        var parsed = parse("{\"samples\":[{\"temperatureC\":31.50,\"energyWh\":1.0e3}]}");

        Map<?, ?> sample = (Map<?, ?>) parsed.samples().get(0);
        assertThat(sample.get("temperatureC")).isEqualTo(new BigDecimal("31.50"));
        assertThat(sample.get("energyWh")).isEqualTo(new BigDecimal("1.0e3"));
    }

    @Test
    void preservesElementOrderAndNonObjectElements() {
        var parsed = parse("{\"samples\":[null, 5, \"text\", [1], {\"sequence\":1}]}");

        assertThat(parsed.samples()).hasSize(5);
        assertThat(parsed.samples().get(0)).isNull();
        assertThat(parsed.samples().get(1)).isEqualTo(5);
        assertThat(parsed.samples().get(2)).isEqualTo("text");
        assertThat(parsed.samples().get(3)).isEqualTo(List.of(1));
        assertThat(parsed.samples().get(4)).isEqualTo(Map.of("sequence", 1));
    }

    @Test
    void keepsObjectKeyOrder() {
        var parsed = parse("{\"samples\":[{\"z\":1,\"a\":2,\"m\":3}]}");

        List<Object> keys = new java.util.ArrayList<>(((Map<?, ?>) parsed.samples().get(0)).keySet());
        assertThat(keys).containsExactly("z", "a", "m");
    }

    @Test
    void chargerIsNullWhenAbsentOrNotAnObject() {
        assertThat(parse("{\"samples\":[{}]}").charger()).isNull();
        assertThat(parse("{\"charger\":\"22kW\",\"samples\":[{}]}").charger()).isNull();
        assertThat(parse("{\"charger\":null,\"samples\":[{}]}").charger()).isNull();
    }

    @Test
    void rejectsBodiesThatAreNotJson() {
        assertBadRequest("", "empty");
        assertBadRequest("   ", "empty");
        assertBadRequest("not json", "not valid JSON");
        assertBadRequest("{\"samples\":[{}]} trailing", "not valid JSON");
    }

    @Test
    void rejectsWrongTopLevelType() {
        assertBadRequest("[]", "JSON object");
        assertBadRequest("null", "JSON object");
        assertBadRequest("42", "JSON object");
    }

    @Test
    void rejectsMissingEmptyOrNonArraySamples() {
        assertBadRequest("{}", "samples is required");
        assertBadRequest("{\"samples\":null}", "must be a JSON array");
        assertBadRequest("{\"samples\":\"x\"}", "must be a JSON array");
        assertBadRequest("{\"samples\":{}}", "must be a JSON array");
        assertBadRequest("{\"samples\":[]}", "at least one sample");
    }

    private static void assertBadRequest(String body, String detailFragment) {
        assertThatThrownBy(() -> IngestBodyParser.parse(body.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOfSatisfying(ProblemException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(400);
                    assertThat(e.getType()).isEqualTo(ProblemType.MALFORMED_REQUEST);
                    assertThat(e.getMessage()).contains(detailFragment);
                });
    }
}
