package telemetry.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Random;
import org.junit.jupiter.api.Test;

class BackoffTest {

    private static final Duration BASE = Duration.ofSeconds(5);
    private static final Duration MAX = Duration.ofMinutes(5);

    @Test
    void ceilingDoublesPerAttemptUntilTheCap() {
        assertThat(Backoff.ceiling(0, BASE, MAX)).isEqualTo(Duration.ofSeconds(5));
        assertThat(Backoff.ceiling(1, BASE, MAX)).isEqualTo(Duration.ofSeconds(10));
        assertThat(Backoff.ceiling(2, BASE, MAX)).isEqualTo(Duration.ofSeconds(20));
        assertThat(Backoff.ceiling(5, BASE, MAX)).isEqualTo(Duration.ofSeconds(160));
        assertThat(Backoff.ceiling(6, BASE, MAX)).isEqualTo(MAX);
    }

    @Test
    void ceilingNeverOverflowsForLargeAttempts() {
        assertThat(Backoff.ceiling(100, BASE, MAX)).isEqualTo(MAX);
        assertThat(Backoff.ceiling(Integer.MAX_VALUE, Duration.ofDays(1), Duration.ofDays(3))).isEqualTo(Duration.ofDays(3));
    }

    @Test
    void negativeAttemptUsesTheBase() {
        assertThat(Backoff.ceiling(-1, BASE, MAX)).isEqualTo(BASE);
    }

    @Test
    void fullJitterIsUniformlyBoundedByTheCeiling() {
        Random random = new Random(7);
        long seenMax = 0;
        for (int i = 0; i < 5_000; i++) {
            Duration delay = Backoff.delay(2, BASE, MAX, random);
            assertThat(delay).isBetween(Duration.ZERO, Duration.ofSeconds(20));
            seenMax = Math.max(seenMax, delay.toMillis());
        }
        // Full jitter spans the whole window, not just the top of it.
        assertThat(seenMax).isGreaterThan(Duration.ofSeconds(18).toMillis());
    }

    @Test
    void delayIsZeroOnlyWhenTheRandomDrawIsZero() {
        Random random = new Random(1) {
            @Override
            public long nextLong(long bound) {
                return 0L;
            }
        };
        assertThat(Backoff.delay(3, BASE, MAX, random)).isEqualTo(Duration.ZERO);
    }
}
