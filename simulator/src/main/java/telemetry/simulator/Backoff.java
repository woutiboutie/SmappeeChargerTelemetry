package telemetry.simulator;

import java.time.Duration;
import java.util.random.RandomGenerator;

/** Exponential backoff with full jitter (ADR 0012): {@code random(0, min(max, base * 2^attempt))}. */
final class Backoff {

    /** Largest exponent used, so the shift can never overflow. */
    static final int MAX_EXPONENT = 30;

    private Backoff() {
    }

    /** The upper bound of the jitter window for {@code attempt} (0 for the first retry). */
    static Duration ceiling(int attempt, Duration base, Duration max) {
        int exponent = Math.min(Math.max(attempt, 0), MAX_EXPONENT);
        long baseMs = base.toMillis();
        long maxMs = max.toMillis();
        long scaled = baseMs > (Long.MAX_VALUE >> exponent) ? maxMs : baseMs << exponent;
        return Duration.ofMillis(Math.min(maxMs, scaled));
    }

    /** A random delay in {@code [0, ceiling(attempt)]}. */
    static Duration delay(int attempt, Duration base, Duration max, RandomGenerator random) {
        long ceilingMs = ceiling(attempt, base, max).toMillis();
        return Duration.ofMillis(random.nextLong(ceilingMs + 1));
    }
}
