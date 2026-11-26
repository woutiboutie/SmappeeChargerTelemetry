package telemetry.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;

/**
 * Immutable thresholds of sample validation (Tier 1, ADR 0005), plausibility (Tier 2) and the batch limit.
 * Built from the {@code telemetry.validation} configuration; {@link #defaults()} gives the documented defaults.
 *
 * @param futureTolerance timestamps further ahead of server time are rejected (ADR 0005, 300 s)
 * @param maxSampleAge timestamps older than server time minus this are rejected (ADR 0005, 90 days)
 * @param driftFlag snapping that moves a timestamp by more than this is flagged CLOCK_DRIFT (ADR 0006, 30 s)
 * @param temperatureMin lower bound of the operating range, flagged outside (ADR 0005)
 * @param temperatureMax upper bound of the operating range, flagged outside (ADR 0005)
 * @param ratedPowerMinW lower bound of the valid rated power, in watts (ADR 0013)
 * @param ratedPowerMaxW upper bound of the valid rated power, in watts (ADR 0013)
 * @param maxBatchSize most samples accepted in one push (ADR 0004)
 */
record ValidationSettings(Duration futureTolerance, Duration maxSampleAge, Duration driftFlag,
                          BigDecimal temperatureMin, BigDecimal temperatureMax,
                          int ratedPowerMinW, int ratedPowerMaxW, int maxBatchSize) {

    /** Physical lower limit of temperature (Tier 1, ADR 0005). */
    static final BigDecimal PHYSICAL_TEMPERATURE_MIN = new BigDecimal("-273.15");
    /** Physical upper limit of temperature (Tier 1, ADR 0005). */
    static final BigDecimal PHYSICAL_TEMPERATURE_MAX = new BigDecimal("1000.00");

    ValidationSettings {
        requireNonNull(futureTolerance, "futureTolerance");
        requireNonNull(maxSampleAge, "maxSampleAge");
        requireNonNull(driftFlag, "driftFlag");
        requireNonNull(temperatureMin, "temperatureMin");
        requireNonNull(temperatureMax, "temperatureMax");
        if (futureTolerance.isNegative() || driftFlag.isNegative()) {
            throw new IllegalArgumentException("tolerances must not be negative");
        }
        if (maxSampleAge.isNegative() || maxSampleAge.isZero()) {
            throw new IllegalArgumentException("maxSampleAge must be positive");
        }
        temperatureMin = temperatureMin.setScale(2, RoundingMode.HALF_UP);
        temperatureMax = temperatureMax.setScale(2, RoundingMode.HALF_UP);
        if (temperatureMin.compareTo(temperatureMax) > 0) {
            throw new IllegalArgumentException("temperatureMin must not exceed temperatureMax");
        }
        if (ratedPowerMinW <= 0 || ratedPowerMaxW < ratedPowerMinW) {
            throw new IllegalArgumentException("rated power range must be positive and ordered");
        }
        if (maxBatchSize < 1) {
            throw new IllegalArgumentException("maxBatchSize must be at least 1");
        }
    }

    static ValidationSettings defaults() {
        return new ValidationSettings(Duration.ofSeconds(300), Duration.ofDays(90), Duration.ofSeconds(30),
                new BigDecimal("-40.00"), new BigDecimal("90.00"), 1_000, 350_000, 500);
    }

    private static void requireNonNull(Object value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " must not be null");
        }
    }
}
