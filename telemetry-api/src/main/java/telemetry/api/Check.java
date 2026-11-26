package telemetry.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Argument checks shared by the record constructors. Package-private on purpose. */
final class Check {

    private Check() {
    }

    static <T> T nonNull(T value, String name) {
        return Objects.requireNonNull(value, name + " must not be null");
    }

    static String nonBlank(String value, String name) {
        if (nonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    static Instant aligned(Instant value, String name) {
        if (!Intervals.isAligned(nonNull(value, name))) {
            throw new IllegalArgumentException(name + " must be on a 5-minute boundary: " + value);
        }
        return value;
    }

    static long nonNegative(long value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must be >= 0: " + value);
        }
        return value;
    }

    static void positive(long value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be > 0: " + value);
        }
    }

    static void nonNegativeIfPresent(Long value, String name) {
        if (value != null) {
            nonNegative(value, name);
        }
    }

    static void temperature(BigDecimal value) {
        if (value != null && value.scale() != 2) {
            throw new IllegalArgumentException("temperatureC must have scale 2 (DECIMAL(6,2)): " + value);
        }
    }

    static <T> List<T> copy(List<T> values, String name) {
        nonNull(values, name);
        return List.copyOf(values);
    }

    static Set<QualityFlag> flags(Collection<QualityFlag> flags) {
        if (flags == null || flags.isEmpty()) {
            return Set.of();
        }
        return java.util.Collections.unmodifiableSet(EnumSet.copyOf(flags));
    }
}
