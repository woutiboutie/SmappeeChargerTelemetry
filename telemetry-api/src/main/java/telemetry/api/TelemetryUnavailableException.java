package telemetry.api;

import java.time.Duration;

/**
 * The backend cannot serve the request right now: database down, or another push for the same charger still
 * holds the lock: {@code 503} with {@code Retry-After} (ADR 0010, 0011). The store turns connection failures and
 * lock-wait timeouts into this type, so REST never sees a persistence exception.
 */
public class TelemetryUnavailableException extends TelemetryException {

    private static final long serialVersionUID = 1L;

    private final Duration retryAfter;

    public TelemetryUnavailableException(String message, Duration retryAfter, Throwable cause) {
        super(message, cause);
        if (retryAfter == null || retryAfter.isNegative()) {
            throw new IllegalArgumentException("retryAfter must be a non-negative duration");
        }
        this.retryAfter = retryAfter;
    }

    public Duration getRetryAfter() {
        return retryAfter;
    }
}
