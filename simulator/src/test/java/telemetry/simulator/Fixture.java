package telemetry.simulator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Wires a simulator to a fake clock, a fake sleeper, a local ingest server and a state directory. */
final class Fixture implements AutoCloseable {

    static final Instant START = Instant.parse("2026-11-26T14:02:00Z");

    final Path dir;
    final MutableClock clock = new MutableClock(START);
    final FakeIngest ingest = new FakeIngest();
    final List<Duration> sleeps = new ArrayList<>();
    final Random random = new Random(42);

    /** When set, the first sleep at or after this instant throws {@link Halt} to stop a retry loop. */
    Instant haltAt;

    /** When true (the default) every fault probability is zero unless the test overrides it. */
    boolean quiet = true;

    Fixture(Path dir) {
        this.dir = dir;
    }

    /** Thrown by the sleeper to break out of a retry loop that would otherwise never end. */
    static final class Halt extends RuntimeException {
        Halt() {
            super("halted by test");
        }
    }

    Map<String, String> env(Map<String, String> overrides) {
        Map<String, String> env = new HashMap<>();
        env.put("CHARGER_ID", "charger-test");
        env.put("INGEST_URL", ingest.ingestUrl().toString());
        env.put("STATE_DIR", dir.toString());
        env.put("PROFILE", "clean");
        env.put("BACKFILL_HOURS", "1");
        if (quiet) {
            for (Fault fault : Fault.values()) {
                env.put(fault.envName(), "0");
            }
        }
        env.putAll(overrides);
        return env;
    }

    Config config(Map<String, String> overrides) {
        return Config.fromEnv(env(overrides));
    }

    Simulator simulator(Map<String, String> overrides) {
        return simulator(overrides, null);
    }

    Simulator simulator(Map<String, String> overrides, Uplink uplink) {
        Config config = config(overrides);
        Uplink effective = uplink != null ? uplink : new HttpUplink(config.samplesUri(), Duration.ofSeconds(10));
        return new Simulator(config, clock, random, this::sleep, effective, new StateStore(dir));
    }

    private void sleep(Duration duration) {
        if (haltAt != null && !clock.instant().isBefore(haltAt)) {
            throw new Halt();
        }
        sleeps.add(duration);
        clock.advance(duration);
    }

    /** Ticks the simulator until the fake clock reaches {@code until}, as the real loop would. */
    void runUntil(Simulator simulator, Instant until) {
        while (clock.instant().isBefore(until)) {
            Duration step = simulator.tick();
            Duration remaining = Duration.between(clock.instant(), until);
            clock.advance(step.compareTo(remaining) < 0 ? step : remaining);
        }
    }

    /**
     * Sequences of dead-lettered samples in file order. Empty when nothing was dead-lettered. Lines without a
     * {@code sample} (the MALFORMED probe's raw body) are not samples and are skipped.
     */
    List<Long> deadLetterSequences() {
        Path file = dir.resolve(StateStore.DEAD_LETTER_FILE);
        List<Long> out = new ArrayList<>();
        if (!Files.exists(file)) {
            return out;
        }
        try {
            for (String line : Files.readAllLines(file)) {
                var node = TestJson.parse(line);
                if (node.has("sample")) {
                    out.add(node.get("sample").get("sequence").asLong());
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    @Override
    public void close() {
        ingest.close();
    }
}
