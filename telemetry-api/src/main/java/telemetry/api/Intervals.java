package telemetry.api;

import java.time.Duration;
import java.time.Instant;

/**
 * The 5-minute measurement grid (ADR 0006). Every {@code intervalStart} is aligned to it, in UTC.
 */
public final class Intervals {

    /** Length of one measurement interval. */
    public static final Duration LENGTH = Duration.ofMinutes(5);

    private static final long LENGTH_SECONDS = LENGTH.getSeconds();

    private Intervals() {
    }

    /** True when the instant lies exactly on a 5-minute boundary (second and sub-second zero). */
    public static boolean isAligned(Instant instant) {
        return instant.getNano() == 0 && Math.floorMod(instant.getEpochSecond(), LENGTH_SECONDS) == 0;
    }
}
