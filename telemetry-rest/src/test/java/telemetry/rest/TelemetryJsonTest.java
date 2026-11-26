package telemetry.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static telemetry.rest.JsonSupport.fieldNames;
import static telemetry.rest.JsonSupport.json;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

import telemetry.api.Coverage;
import telemetry.api.EnergyExclusion;
import telemetry.api.EnergyReport;
import telemetry.api.EnergyReset;
import telemetry.api.ExclusionReason;
import telemetry.api.IngestCounts;
import telemetry.api.LatestReading;
import telemetry.api.QualityFlag;
import telemetry.api.Reading;
import telemetry.api.ReadingAt;
import telemetry.api.ReadingPoint;

/** Wire-format checks against the ADR 0007, 0008 and 0011 examples, through the provider's ObjectMapper. */
class TelemetryJsonTest {

    @Test
    void latestReadingMatchesAdr0008Shape() throws Exception {
        Reading reading = new Reading(Instant.parse("2026-11-26T14:00:00Z"), 1564630L, new BigDecimal("31.50"),
                22000, 18234L, Instant.parse("2026-11-26T14:00:03.218114Z"), Set.of());
        var latest = new LatestReading("charger-001", Instant.parse("2026-11-26T14:00:03.218114Z"), reading, 1);

        JsonNode node = json(Bodies.LatestBody.of(latest));

        assertThat(fieldNames(node)).containsExactlyInAnyOrder("chargerId", "lastPushAt", "reading");
        assertThat(fieldNames(node.get("reading"))).containsExactlyInAnyOrder("intervalStart", "energyWh",
                "temperatureC", "ratedPowerW", "sourceSequence", "recordedAt", "flags", "revisionCount");
        assertThat(node.get("lastPushAt").asText()).isEqualTo("2026-11-26T14:00:03.218114Z");
        assertThat(node.get("reading").get("intervalStart").asText()).isEqualTo("2026-11-26T14:00:00Z");
        assertThat(node.get("reading").get("temperatureC").decimalValue()).isEqualByComparingTo("31.50");
        assertThat(node.get("reading").get("temperatureC").isNumber()).isTrue();
        assertThat(node.get("reading").get("flags").isArray()).isTrue();
        assertThat(node.get("reading").get("revisionCount").asInt()).isEqualTo(1);
    }

    @Test
    void latestWithoutDataIsNullReadingInSameShape() throws Exception {
        var latest = new LatestReading("charger-001", Instant.parse("2026-11-26T14:00:00Z"), null, 0);

        JsonNode node = json(Bodies.LatestBody.of(latest));

        assertThat(fieldNames(node)).containsExactlyInAnyOrder("chargerId", "lastPushAt", "reading");
        assertThat(node.get("reading").isNull()).isTrue();
    }

    @Test
    void readingAtOmitsRevisionCountAndKeepsWrapper() throws Exception {
        Reading reading = new Reading(Instant.parse("2026-11-26T15:05:00Z"), 101650L, null, null, 1218L,
                Instant.parse("2026-11-26T09:00:11Z"), EnumSet.of(QualityFlag.RATED_POWER_INVALID));
        var at = new ReadingAt("charger-001", Instant.parse("2026-11-26T23:59:00Z"), reading);

        JsonNode node = json(Bodies.ReadingAtBody.of(at));

        assertThat(fieldNames(node)).containsExactlyInAnyOrder("chargerId", "asOf", "reading");
        assertThat(fieldNames(node.get("reading"))).doesNotContain("revisionCount");
        assertThat(node.get("asOf").asText()).isEqualTo("2026-11-26T23:59:00Z");
        assertThat(node.get("reading").get("energyWh").asLong()).isEqualTo(101650L);
        assertThat(node.get("reading").get("temperatureC").isNull()).isTrue();
        assertThat(node.get("reading").get("flags").get(0).asText()).isEqualTo("RATED_POWER_INVALID");
    }

    @Test
    void energyReportMatchesAdr0007Example() throws Exception {
        var report = new EnergyReport("charger-001",
                Instant.parse("2026-11-26T00:00:00Z"), Instant.parse("2026-11-26T12:00:00Z"),
                Instant.parse("2026-11-26T15:42:10.123456Z"), 41350L, false,
                new ReadingPoint(Instant.parse("2026-11-26T00:00:00Z"), 1523400L),
                new ReadingPoint(Instant.parse("2026-11-26T11:55:00Z"), 14870L),
                new Coverage(145, 139, 6),
                List.of(new EnergyReset(Instant.parse("2026-11-26T08:15:00Z"), 1550000L, 120L)),
                List.<EnergyExclusion>of(new EnergyExclusion(Instant.parse("2026-11-26T03:00:00Z"), 99L,
                        ExclusionReason.SPIKE)));

        JsonNode node = json(Bodies.EnergyBody.of(report));

        assertThat(fieldNames(node)).containsExactlyInAnyOrder("chargerId", "from", "to", "asOf", "energyWh",
                "complete", "firstReading", "lastReading", "coverage", "resets", "excluded");
        assertThat(node.get("asOf").asText()).isEqualTo("2026-11-26T15:42:10.123456Z");
        assertThat(node.get("complete").asBoolean()).isFalse();
        assertThat(fieldNames(node.get("firstReading"))).containsExactlyInAnyOrder("intervalStart", "energyWh");
        assertThat(fieldNames(node.get("coverage"))).containsExactlyInAnyOrder("expectedReadings",
                "presentReadings", "missingReadings");
        assertThat(node.get("coverage").get("missingReadings").asInt()).isEqualTo(6);
        assertThat(fieldNames(node.get("resets").get(0))).containsExactlyInAnyOrder("intervalStart", "fromWh", "toWh");
        assertThat(node.get("excluded").get(0).get("reason").asText()).isEqualTo("SPIKE");
    }

    @Test
    void energyWithFewerThanTwoReadingsHasNullTotalAndNullPoints() throws Exception {
        var report = new EnergyReport("charger-001", Instant.parse("2026-11-26T00:00:00Z"),
                Instant.parse("2026-11-26T00:00:00Z"), Instant.parse("2026-11-26T01:00:00Z"), null, false, null, null,
                new Coverage(1, 0, 1), List.of(), List.of());

        JsonNode node = json(Bodies.EnergyBody.of(report));

        assertThat(node.get("energyWh").isNull()).isTrue();
        assertThat(node.get("firstReading").isNull()).isTrue();
        assertThat(node.get("lastReading").isNull()).isTrue();
    }

    @Test
    void ingestResponseHasSummaryAndPerSampleOutcomes() throws Exception {
        var counts = new IngestCounts(2, 1, 1, 0, 1);
        var result = new telemetry.api.IngestResult(7L, Instant.parse("2026-11-26T19:15:20Z"), counts, List.of(
                new telemetry.api.SampleResult(0, Instant.parse("2026-11-26T14:00:00Z"), 18234L,
                        telemetry.api.SampleOutcome.CREATED, EnumSet.of(QualityFlag.CLOCK_DRIFT)),
                new telemetry.api.SampleResult(1, Instant.parse("2026-11-26T14:05:00Z"), 18235L,
                        telemetry.api.SampleOutcome.DUPLICATE, Set.of())));

        JsonNode node = json(Bodies.IngestBody.of(result));

        assertThat(fieldNames(node)).containsExactlyInAnyOrder("batchId", "recordedAt", "summary", "samples");
        assertThat(fieldNames(node.get("summary"))).containsExactlyInAnyOrder("sampleCount", "created", "duplicate",
                "conflict", "flagged");
        assertThat(node.get("samples").get(0).get("outcome").asText()).isEqualTo("CREATED");
        assertThat(node.get("samples").get(0).get("flags").get(0).asText()).isEqualTo("CLOCK_DRIFT");
        assertThat(node.get("samples").get(1).get("outcome").asText()).isEqualTo("DUPLICATE");
        assertThat(node.get("samples").get(1).get("flags").isEmpty()).isTrue();
    }

    @Test
    void instantsAreIsoUtcWithoutTimestampsOrNanosWhenZero() throws Exception {
        var at = new ReadingAt("charger-001", Instant.parse("2026-11-26T14:00:00Z"), null);

        JsonNode node = json(Bodies.ReadingAtBody.of(at));

        assertThat(node.get("asOf").isTextual()).isTrue();
        assertThat(node.get("asOf").asText()).isEqualTo("2026-11-26T14:00:00Z");
    }
}
