package telemetry.rest;

import java.time.Duration;

/** Formats a {@code Retry-After} delta in whole seconds, rounded up and at least 1 (RFC 9110). */
final class RetryAfter {

    private RetryAfter() {
    }

    static String seconds(Duration retryAfter) {
        long millis = retryAfter.toMillis();
        long seconds = (millis + 999) / 1000;
        return String.valueOf(Math.max(1, seconds));
    }
}
