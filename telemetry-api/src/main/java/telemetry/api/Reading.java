package telemetry.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;

/**
 * The current belief about one interval (ADR 0001, 0003): the revision with the greatest
 * {@code (recordedAt, sourceSequence)} at the requested point in time.
 *
 * @param intervalStart interval the reading is labelled with, UTC, aligned to 5 minutes
 * @param energyWh cumulative register value, or {@code null}
 * @param temperatureC temperature with scale 2, or {@code null}
 * @param ratedPowerW effective rating stored with the revision, or {@code null}
 * @param sourceSequence sequence of the believed revision
 * @param recordedAt transaction time of the believed revision
 * @param flags quality flags of the believed revision
 */
public record Reading(Instant intervalStart, Long energyWh, BigDecimal temperatureC, Integer ratedPowerW,
                      long sourceSequence, Instant recordedAt, Set<QualityFlag> flags) {

    public Reading {
        Check.aligned(intervalStart, "intervalStart");
        Check.nonNegativeIfPresent(energyWh, "energyWh");
        Check.temperature(temperatureC);
        if (ratedPowerW != null && ratedPowerW <= 0) {
            throw new IllegalArgumentException("ratedPowerW must be > 0 when present: " + ratedPowerW);
        }
        Check.nonNegative(sourceSequence, "sourceSequence");
        Check.nonNull(recordedAt, "recordedAt");
        flags = Check.flags(flags);
    }
}
