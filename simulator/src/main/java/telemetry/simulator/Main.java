package telemetry.simulator;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.SplittableRandom;

/** Entry point of the charger simulator. Configuration comes from environment variables, see {@link Config}. */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws IOException {
        Config config;
        try {
            config = Config.fromEnv(System.getenv());
        } catch (IllegalArgumentException e) {
            System.err.println("invalid configuration: " + e.getMessage());
            System.exit(2);
            return;
        }
        Simulator simulator = new Simulator(
                config,
                Clock.systemUTC(),
                new SplittableRandom(),
                Main::sleep,
                new HttpUplink(config.samplesUri(), Duration.ofSeconds(10)),
                new StateStore(config.stateDir()));
        simulator.run();
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(Math.max(1L, duration.toMillis()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while sleeping", e);
        }
    }
}
