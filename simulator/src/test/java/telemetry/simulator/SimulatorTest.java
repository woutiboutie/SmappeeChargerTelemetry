package telemetry.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SimulatorTest {

    @TempDir
    Path dir;

    private Fixture f;

    @BeforeEach
    void setUp() {
        f = new Fixture(dir);
    }

    @AfterEach
    void tearDown() {
        f.close();
    }

    private static List<Long> range(long fromInclusive, long toInclusive) {
        return LongStream.rangeClosed(fromInclusive, toInclusive).boxed().toList();
    }

    private static FakeIngest.Reply ok() {
        return new FakeIngest.Reply(200, "{}");
    }

    private static List<JsonNode> samples(FakeIngest.Request request) {
        return FakeIngest.samples(request);
    }

    private static FakeIngest.Reply indexedError(int status, List<Integer> indices) {
        String errors = indices.stream()
                .map(i -> "{\"index\":" + i + ",\"field\":\"energyWh\",\"code\":\"NEGATIVE\",\"message\":\"negative\"}")
                .collect(Collectors.joining(","));
        return new FakeIngest.Reply(status, "{\"status\":" + status + ",\"errors\":[" + errors + "]}");
    }

    @Test
    void backfillsOneHourOnFirstStartAndPushesItWithTheChargerObject() throws Exception {
        Simulator sim = f.simulator(Map.of());
        sim.start();

        List<FakeIngest.Request> requests = f.ingest.requests();
        assertThat(requests).hasSize(1);
        FakeIngest.Request request = requests.get(0);
        assertThat(request.path()).isEqualTo("/api/v1/chargers/charger-test/samples");
        assertThat(request.contentType()).isEqualTo("application/json");

        JsonNode body = TestJson.parse(request.body());
        assertThat(body.get("charger").get("ratedPowerW").asInt()).isEqualTo(22_000);
        assertThat(body.get("charger").get("firmwareVersion").asText()).isEqualTo("2.4.1");

        List<JsonNode> samples = samples(request);
        assertThat(samples).hasSize(12);
        assertThat(FakeIngest.sequences(request)).isEqualTo(range(1, 12));
        assertThat(samples.get(0).get("timestamp").asText()).isEqualTo("2026-11-26T13:05:00Z");
        assertThat(samples.get(11).get("timestamp").asText()).isEqualTo("2026-11-26T14:00:00Z");
        for (JsonNode sample : samples) {
            assertThat(Instant.parse(sample.get("timestamp").asText()).getEpochSecond() % 300).isZero();
            assertThat(sample.has("temperatureC")).isTrue();
        }
        long previous = -1;
        for (JsonNode sample : samples) {
            assertThat(sample.get("energyWh").asLong()).isGreaterThanOrEqualTo(previous);
            previous = sample.get("energyWh").asLong();
        }

        assertThat(sim.state().buffer).isEmpty();
        assertThat(sim.state().acked).hasSize(12);
        assertThat(sim.state().nextSequence).isEqualTo(13);
        assertThat(f.sleeps).isEmpty();
        assertThat(f.deadLetterSequences()).isEmpty();
    }

    @Test
    void halvesTheBatchOn413AndDeliversEverything() throws Exception {
        f.ingest.respond(r -> samples(r).size() > 2 ? new FakeIngest.Reply(413, "{\"status\":413}") : ok());
        Simulator sim = f.simulator(Map.of());
        sim.start();

        List<FakeIngest.Request> accepted = f.ingest.requests().stream()
                .filter(r -> samples(r).size() <= 2).toList();
        List<Long> delivered = accepted.stream().flatMap(r -> FakeIngest.sequences(r).stream()).toList();
        assertThat(delivered).isEqualTo(range(1, 12));
        assertThat(f.ingest.requests().stream().map(r -> samples(r).size())).contains(12, 6, 3, 1);
        assertThat(sim.state().buffer).isEmpty();
        assertThat(f.deadLetterSequences()).isEmpty();
    }

    @Test
    void aSingleSampleThatIsStillTooLargeIsDeadLettered() throws Exception {
        f.ingest.respond(r -> new FakeIngest.Reply(413, "{\"status\":413}"));
        Simulator sim = f.simulator(Map.of());
        sim.start();

        assertThat(f.deadLetterSequences()).isEqualTo(range(1, 12));
        assertThat(sim.state().buffer).isEmpty();
        assertThat(sim.state().acked).isEmpty();
    }

    @Test
    void unprocessableSamplesAreDeadLetteredByIndexAndTheRestIsResent() throws Exception {
        f.ingest.respond(r -> {
            List<JsonNode> s = samples(r);
            List<Integer> bad = new ArrayList<>();
            for (int i = 0; i < s.size(); i++) {
                long sequence = s.get(i).get("sequence").asLong();
                if (sequence == 2 || sequence == 4) {
                    bad.add(i);
                }
            }
            return bad.isEmpty() ? ok() : indexedError(422, bad);
        });
        Simulator sim = f.simulator(Map.of());
        sim.start();

        assertThat(f.deadLetterSequences()).containsExactly(2L, 4L);
        List<FakeIngest.Request> requests = f.ingest.requests();
        assertThat(requests).hasSize(2);
        assertThat(FakeIngest.sequences(requests.get(1)))
                .isEqualTo(List.of(1L, 3L, 5L, 6L, 7L, 8L, 9L, 10L, 11L, 12L));
        assertThat(sim.state().buffer).isEmpty();
        assertThat(sim.state().acked.stream().map(Sample::sequence).toList())
                .isEqualTo(List.of(1L, 3L, 5L, 6L, 7L, 8L, 9L, 10L, 11L, 12L));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 415})
    void aRejectedRequestDeadLettersTheWholeBatchWithoutRetrying(int status) throws Exception {
        f.ingest.respond(r -> new FakeIngest.Reply(status, "{\"status\":" + status + "}"));
        Simulator sim = f.simulator(Map.of());
        sim.start();

        assertThat(f.ingest.requests()).hasSize(1);
        assertThat(f.deadLetterSequences()).isEqualTo(range(1, 12));
        assertThat(sim.state().buffer).isEmpty();
        assertThat(f.sleeps).isEmpty();
    }

    @Test
    void theSampleIsInTheStateFileBeforeTheFirstSend() throws Exception {
        AtomicBoolean persistedFirst = new AtomicBoolean(false);
        f.ingest.respond(r -> {
            if (f.ingest.requests().size() == 1) {
                try {
                    JsonNode onDisk = TestJson.parse(Files.readString(dir.resolve(StateStore.STATE_FILE)));
                    persistedFirst.set(onDisk.get("buffer").size() == 12);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            return ok();
        });
        f.simulator(Map.of()).start();

        assertThat(f.ingest.requests()).hasSize(1);
        assertThat(persistedFirst).isTrue();
    }

    @Test
    void unavailableRetriesTheIdenticalBatchWithBackoff() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        f.ingest.respond(r -> calls.incrementAndGet() <= 2 ? new FakeIngest.Reply(503, "") : ok());
        Simulator sim = f.simulator(Map.of());
        sim.start();

        List<FakeIngest.Request> requests = f.ingest.requests();
        assertThat(requests).hasSize(3);
        assertThat(requests.get(1).body()).isEqualTo(requests.get(0).body());
        assertThat(requests.get(2).body()).isEqualTo(requests.get(0).body());
        assertThat(f.sleeps).hasSize(2);
        assertThat(f.sleeps.get(0)).isBetween(Duration.ZERO, Duration.ofSeconds(5));
        assertThat(f.sleeps.get(1)).isBetween(Duration.ZERO, Duration.ofSeconds(10));
        assertThat(sim.state().buffer).isEmpty();
        assertThat(f.deadLetterSequences()).isEmpty();
    }

    @Test
    void transportFailuresAreRetriedLikeUnavailable() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        Uplink uplink = body -> calls.incrementAndGet() <= 2
                ? Uplink.Result.transportFailure("connection refused")
                : new Uplink.Result(200, "{}", null);
        Simulator sim = f.simulator(Map.of(), uplink);
        sim.start();

        assertThat(calls.get()).isEqualTo(3);
        assertThat(f.sleeps).hasSize(2);
        assertThat(sim.state().buffer).isEmpty();
        assertThat(f.deadLetterSequences()).isEmpty();
    }

    @Test
    void aBatchThatAlwaysFailsWith500IsBisectedAndOnlyThePoisonSampleIsDeadLettered() throws Exception {
        f.ingest.respond(r -> FakeIngest.sequences(r).contains(5L)
                ? new FakeIngest.Reply(500, "{\"status\":500}")
                : ok());
        Simulator sim = f.simulator(Map.of());
        sim.start();

        assertThat(f.deadLetterSequences()).containsExactly(5L);
        // Every request without sequence 5 was accepted (200), so all other samples were delivered.
        List<Long> accepted = f.ingest.requests().stream()
                .filter(r -> !FakeIngest.sequences(r).contains(5L))
                .flatMap(r -> FakeIngest.sequences(r).stream())
                .toList();
        List<Long> expected = range(1, sim.state().nextSequence - 1).stream().filter(s -> s != 5L).toList();
        assertThat(Set.copyOf(accepted)).isEqualTo(Set.copyOf(expected));
        assertThat(sim.state().buffer).isEmpty();
    }

    @Test
    void theBufferIsBoundedAndDropsTheOldestWhileTheBackendIsDown() {
        f.haltAt = Fixture.START.plus(Duration.ofHours(1));
        f.ingest.respond(r -> new FakeIngest.Reply(503, ""));
        Simulator sim = f.simulator(Map.of("BUFFER_MAX_SAMPLES", "5"));

        assertThatThrownBy(sim::start).isInstanceOf(Fixture.Halt.class);

        ChargerState state = sim.state();
        assertThat(state.buffer).hasSize(5);
        List<Long> sequences = state.buffer.stream().map(Sample::sequence).toList();
        for (int i = 1; i < sequences.size(); i++) {
            assertThat(sequences.get(i)).isEqualTo(sequences.get(i - 1) + 1);
        }
        assertThat(sequences.get(4)).isEqualTo(state.nextSequence - 1);
        assertThat(state.nextSequence - 1).isGreaterThan(20L);
    }

    @Test
    void aRestartResumesTheSameDeviceWithoutRebackfilling() throws Exception {
        Simulator first = f.simulator(Map.of());
        first.start();
        f.runUntil(first, Fixture.START.plus(Duration.ofMinutes(18)));

        // Restart after twenty minutes of downtime.
        f.clock.advance(Duration.ofMinutes(20));
        Simulator second = f.simulator(Map.of());
        second.start();
        f.runUntil(second, f.clock.instant().plus(Duration.ofMinutes(10)));

        List<FakeIngest.Request> requests = f.ingest.requests();
        List<Long> sequences = requests.stream().flatMap(r -> FakeIngest.sequences(r).stream()).toList();
        assertThat(sequences).isEqualTo(range(1, sequences.size()));

        List<String> timestamps = requests.stream()
                .flatMap(r -> samples(r).stream())
                .map(s -> s.get("timestamp").asText())
                .toList();
        assertThat(timestamps).doesNotHaveDuplicates();
        assertThat(timestamps.get(0)).isEqualTo("2026-11-26T13:05:00Z");
        assertThat(second.state().nextSequence).isEqualTo(sequences.size() + 1L);
    }

    @Test
    void thePushOffsetIsChosenOnceAndPersisted() throws Exception {
        Simulator first = f.simulator(Map.of());
        first.start();
        int chosen = first.state().pushOffsetSeconds;
        assertThat(chosen).isBetween(0, 60);

        Simulator restarted = f.simulator(Map.of());
        restarted.start();
        assertThat(restarted.state().pushOffsetSeconds).isEqualTo(chosen);

        try (Fixture other = new Fixture(dir.resolve("explicit"))) {
            other.simulator(Map.of("PUSH_OFFSET", "7")).start();
            Simulator again = other.simulator(Map.of());
            again.start();
            assertThat(again.state().pushOffsetSeconds).isEqualTo(7);
        }
    }

    @Test
    void malformedRequestsNeverTouchTheBufferedSamples() throws Exception {
        f.ingest.respond(r -> TestJson.isValidJson(r.body()) ? ok() : new FakeIngest.Reply(400, "{\"status\":400}"));
        Simulator sim = f.simulator(Map.of("FAULT_MALFORMED_PROBABILITY", "1"));
        sim.start();
        f.runUntil(sim, Fixture.START.plus(Duration.ofMinutes(30)));

        List<FakeIngest.Request> requests = f.ingest.requests();
        List<FakeIngest.Request> broken = requests.stream().filter(r -> !TestJson.isValidJson(r.body())).toList();
        List<FakeIngest.Request> valid = requests.stream().filter(r -> TestJson.isValidJson(r.body())).toList();
        assertThat(broken).isNotEmpty();
        long lastSequence = sim.state().nextSequence - 1;
        assertThat(valid.stream().flatMap(r -> FakeIngest.sequences(r).stream()).toList())
                .isEqualTo(range(1, lastSequence));
        assertThat(sim.state().buffer).isEmpty();
        assertThat(f.deadLetterSequences()).isEmpty();
    }

    @Test
    void profilesHaveTheirFaultsAndCleanDoesNotInjectTheRest() throws Exception {
        Config clean = Config.fromEnv(Map.of("CHARGER_ID", "c"));
        Config flaky = Config.fromEnv(Map.of("CHARGER_ID", "c", "PROFILE", "flaky"));
        Config garbage = Config.fromEnv(Map.of("CHARGER_ID", "c", "PROFILE", "garbage"));

        for (Fault fault : List.of(Fault.OFFLINE, Fault.CORRECTION, Fault.NEGATIVE, Fault.JUMP, Fault.MALFORMED)) {
            assertThat(clean.faultProbabilities().get(fault)).as("clean %s", fault).isZero();
        }
        for (Fault fault : List.of(Fault.OFFLINE, Fault.CORRECTION, Fault.REPLAY_OVERLAP, Fault.DERATE)) {
            assertThat(flaky.faultProbabilities().get(fault)).as("flaky %s", fault).isPositive();
        }
        for (Fault fault : List.of(Fault.NEGATIVE, Fault.JUMP, Fault.METER_SWAP, Fault.MALFORMED, Fault.HOT,
                Fault.BAD_RATING)) {
            assertThat(garbage.faultProbabilities().get(fault)).as("garbage %s", fault).isPositive();
        }
        assertThat(garbage.faultProbabilities().get(Fault.OFFLINE)).isZero();
        assertThat(flaky.faultProbabilities().get(Fault.NEGATIVE)).isZero();

        f.quiet = false;
        Simulator flakySim = f.simulator(Map.of("PROFILE", "flaky"));
        flakySim.start();
        f.runUntil(flakySim, Fixture.START.plus(Duration.ofDays(2)));
        assertThat(flakySim.faults().firedCount(Fault.OFFLINE)).isPositive();
        assertThat(flakySim.faults().firedCount(Fault.CORRECTION)).isPositive();
        assertThat(flakySim.faults().firedCount(Fault.NEGATIVE)).isZero();
        assertThat(flakySim.faults().firedCount(Fault.MALFORMED)).isZero();
    }

    @Test
    void garbageProfileInjectsNegativesAndJumps() throws Exception {
        f.quiet = false;
        Simulator sim = f.simulator(Map.of("PROFILE", "garbage"));
        sim.start();
        f.runUntil(sim, Fixture.START.plus(Duration.ofDays(2)));

        assertThat(sim.faults().firedCount(Fault.NEGATIVE)).isPositive();
        assertThat(sim.faults().firedCount(Fault.JUMP)).isPositive();
        assertThat(sim.faults().firedCount(Fault.OFFLINE)).isZero();
    }

    @Test
    void replayOverlapResendsRecentlyAcknowledgedSamplesWithTheBacklog() throws Exception {
        Simulator sim = f.simulator(Map.of("FAULT_REPLAY_OVERLAP_PROBABILITY", "1"));
        sim.start();
        assertThat(sim.state().acked).hasSize(12);

        // The backend goes away: the charger keeps measuring and retrying until the test halts it.
        f.ingest.respond(r -> new FakeIngest.Reply(503, ""));
        f.haltAt = Fixture.START.plus(Duration.ofMinutes(12));
        assertThatThrownBy(() -> f.runUntil(sim, Fixture.START.plus(Duration.ofMinutes(30))))
                .isInstanceOf(Fixture.Halt.class);
        assertThat(sim.state().buffer.size()).isGreaterThan(1);

        int beforeRecovery = f.ingest.requests().size();
        f.haltAt = null;
        f.ingest.respond(r -> ok());
        f.runUntil(sim, Fixture.START.plus(Duration.ofMinutes(20)));

        FakeIngest.Request firstAfter = f.ingest.requests().get(beforeRecovery);
        List<Long> sequences = FakeIngest.sequences(firstAfter);
        long copies = sequences.stream().filter(s -> s <= 12).count();
        assertThat(copies).isBetween(1L, 5L);
        assertThat(sequences.subList(0, (int) copies)).isEqualTo(range(13 - copies, 12));
        assertThat(sequences.get((int) copies)).isGreaterThan(12L);
        assertThat(f.deadLetterSequences()).isEmpty();

        Set<Long> delivered = f.ingest.requests().stream()
                .flatMap(r -> FakeIngest.sequences(r).stream())
                .collect(Collectors.toSet());
        assertThat(delivered).containsAll(range(1, sim.state().nextSequence - 1));
    }
}
