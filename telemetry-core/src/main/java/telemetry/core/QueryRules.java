package telemetry.core;

import java.time.Duration;
import java.time.Instant;
import telemetry.api.Intervals;
import telemetry.api.InvalidRequestException;

/** Parameter rules of the read side (ADR 0011). Violations are {@link InvalidRequestException} (400). */
final class QueryRules {

    /** Longest {@code from..to} range of readings and energy (ADR 0007, 0011). */
    static final Duration MAX_RANGE = Duration.ofDays(31);
    static final int MIN_LIMIT = 1;
    static final int MAX_LIMIT = 1000;

    private QueryRules() {
    }

    static void chargerId(String chargerId) {
        if (chargerId == null || chargerId.isBlank()) {
            throw new InvalidRequestException("chargerId must not be blank");
        }
    }

    static Instant aligned(Instant instant, String name) {
        if (instant == null) {
            throw new InvalidRequestException(name + " is required");
        }
        if (!Intervals.isAligned(instant)) {
            throw new InvalidRequestException(name + " must be on a 5-minute boundary: " + instant);
        }
        return instant;
    }

    /** {@code null} means now; an instant in the future is rejected (ADR 0011). */
    static Instant asOf(Instant asOf, Instant now) {
        if (asOf == null) {
            return now;
        }
        if (asOf.isAfter(now)) {
            throw new InvalidRequestException("asOf must not be in the future");
        }
        return asOf;
    }

    /** {@code from <= to} and at most 31 days apart. */
    static void range(Instant from, Instant to) {
        if (from.isAfter(to)) {
            throw new InvalidRequestException("from must not be after to");
        }
        if (Duration.between(from, to).compareTo(MAX_RANGE) > 0) {
            throw new InvalidRequestException("range must not exceed 31 days");
        }
    }

    static int limit(int limit) {
        if (limit < MIN_LIMIT || limit > MAX_LIMIT) {
            throw new InvalidRequestException("limit must be between " + MIN_LIMIT + " and " + MAX_LIMIT);
        }
        return limit;
    }
}
