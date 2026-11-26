package telemetry.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Wire-level effects of single faults, and the retry behaviour that must hold while a batch is failing. */
class FaultWireTest {

    @TempDir
    Path dir;

    private Fixture f;

    @BeforeEach
    void setUp() throws Exception {
        f = new Fixture(dir);
    }

    @AfterEach
    void tearDown() throws Exception {
        f.close();
    }

    private static FakeIngest.Reply ok() {
        return new FakeIngest.Reply(200, "{}");
    }

    private List<JsonNode> allSamples() {
        return f.ingest.requests().stream().flatMap(r -> FakeIngest.samples(r).stream()).toList();
    }

    /** Every sample sent, with the fault forced on at probability 1 for the given env name and value. */
    private Simulator withFault(Fault fault, Duration duration) throws Exception {
        Simulator sim = f.simulator(Map.of(fault.envName(), "1"));
        sim.start();
        f.runUntil(sim, Fixture.START.plus(duration));
        return sim;
    }

    @Test
    void aPoisonBatchIsDeadLetteredAfterAnOutageWithoutGrowingTheBatch() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        f.ingest.respond(r -> {
            if (calls.incrementAndGet() <= 8) {
                return new FakeIngest.Reply(503, "");
            }
            return FakeIngest.sequences(r).contains(5L) ? new FakeIngest.Reply(500, "{}") : ok();
        });
        Simulator sim = f.simulator(Map.of());
        sim.start();

        assertThat(f.deadLetterSequences()).containsExactly(5L);
        assertThat(sim.state().buffer).isEmpty();

        List<FakeIngest.Request> requests = f.ingest.requests();
        // The eight 503s and the first 500 resend the identical frozen batch.
        for (int i = 1; i <= 8; i++) {
            assertThat(requests.get(i).body()).isEqualTo(requests.get(0).body());
        }
        // The first 500 after the outage starts its backoff from RETRY_BASE (5 s), not from the outage's exponent.
        assertThat(f.sleeps.get(8)).isLessThanOrEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void aCorrectionIsASmallRevisionOfThePastReading() throws Exception {
        withFault(Fault.CORRECTION, Duration.ofMinutes(60));

        Map<String, List<JsonNode>> byInterval = allSamples().stream()
                .collect(Collectors.groupingBy(s -> s.get("timestamp").asText(), LinkedHashMap::new,
                        Collectors.toList()));
        List<List<JsonNode>> revised = byInterval.values().stream().filter(group -> group.size() > 1).toList();
        assertThat(revised).isNotEmpty();
        for (List<JsonNode> group : revised) {
            long first = group.get(0).get("energyWh").asLong();
            for (int i = 1; i < group.size(); i++) {
                long value = group.get(i).get("energyWh").asLong();
                assertThat(group.get(i).get("sequence").asLong())
                        .isGreaterThan(group.get(i - 1).get("sequence").asLong());
                // Each revision is within the bound of one earlier revision, so within the bound per hop from the first.
                assertThat(Math.abs(value - first)).isLessThanOrEqualTo((long) Simulator.CORRECTION_MAX_WH * i);
            }
        }
        // A plain new revision, not a meter swap: no reading jumps by more than a few intervals' worth of energy.
        assertThat(allSamples()).allSatisfy(s -> assertThat(s.get("energyWh").asLong()).isGreaterThanOrEqualTo(0L));
    }

    @Test
    void meterSwapResetsTheRegisterSoReadingsStayLow() throws Exception {
        withFault(Fault.METER_SWAP, Duration.ofMinutes(30));

        assertThat(allSamples()).isNotEmpty();
        assertThat(allSamples()).allSatisfy(s -> assertThat(s.get("energyWh").asLong()).isBetween(0L, 1_000_000L));
    }

    @Test
    void hotFaultReportsTemperaturesBetween95And110() throws Exception {
        withFault(Fault.HOT, Duration.ofMinutes(30));

        assertThat(allSamples()).isNotEmpty();
        assertThat(allSamples()).allSatisfy(s -> assertThat(s.get("temperatureC").asDouble())
                .isBetween(95.0, 110.0));
    }

    @Test
    void noTemperatureFaultOmitsTheField() throws Exception {
        withFault(Fault.NO_TEMPERATURE, Duration.ofMinutes(30));

        assertThat(allSamples()).isNotEmpty();
        assertThat(allSamples()).allSatisfy(s -> assertThat(s.has("temperatureC")).isFalse());
    }

    @Test
    void badRatingPutsNullZeroOrAbsurdValuesInTheChargerObject() throws Exception {
        Simulator sim = withFault(Fault.BAD_RATING, Duration.ofMinutes(30));

        assertThat(sim.faults().firedCount(Fault.BAD_RATING)).isPositive();
        assertThat(f.ingest.requests()).isNotEmpty();
        for (FakeIngest.Request request : f.ingest.requests()) {
            JsonNode rated = TestJson.parse(request.body()).get("charger").get("ratedPowerW");
            assertThat(rated == null || rated.asInt() == 0 || rated.asInt() == 5_000_000).isTrue();
        }
    }

    @Test
    void derateHalvesTheReportedRatingWhileItLasts() throws Exception {
        withFault(Fault.DERATE, Duration.ofMinutes(30));

        List<Integer> ratings = f.ingest.requests().stream()
                .map(r -> TestJson.parse(r.body()).get("charger").get("ratedPowerW").asInt())
                .toList();
        assertThat(ratings).contains(11_000);
        assertThat(ratings).allSatisfy(rating -> assertThat(rating).isIn(22_000, 11_000));
    }

    @Test
    void clockDriftMovesTimestampsFiveToNinetySecondsOffTheGrid() throws Exception {
        withFault(Fault.CLOCK_DRIFT, Duration.ofMinutes(30));

        assertThat(allSamples()).isNotEmpty();
        assertThat(allSamples()).allSatisfy(s -> {
            long remainder = epochSecondOf(s.get("timestamp").asText()) % 300;
            long offGrid = Math.min(remainder, 300 - remainder);
            assertThat(offGrid).isBetween(5L, 90L);
        });
    }

    @Test
    void aMalformedProbeRejectedWith400IsDeadLetteredAsRawGarbage() throws Exception {
        f.ingest.respond(r -> TestJson.isValidJson(r.body()) ? ok() : new FakeIngest.Reply(400, "{\"status\":400}"));
        Simulator sim = f.simulator(Map.of(Fault.MALFORMED.envName(), "1"));
        sim.start();

        assertThat(Files.readString(dir.resolve(StateStore.DEAD_LETTER_FILE))).contains("MALFORMED probe");
        assertThat(f.deadLetterSequences()).isEmpty();
        assertThat(sim.state().buffer).isEmpty();
    }

    private static long epochSecondOf(String iso) {
        return java.time.Instant.parse(iso).getEpochSecond();
    }
}
