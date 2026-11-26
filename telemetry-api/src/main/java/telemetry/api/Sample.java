package telemetry.api;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One measurement as core accepted it: field types checked, timestamp snapped to the interval grid,
 * temperature normalised to scale 2 (ADR 0005, 0006).
 *
 * @param reportedAt raw charger timestamp before snapping
 * @param intervalStart the interval the measurement describes, aligned to 5 minutes, UTC
 * @param sequence charger-assigned, monotonically increasing sequence (ADR 0002)
 * @param energyWh cumulative active-energy register in Wh, or {@code null}
 * @param temperatureC temperature with scale 2, or {@code null}
 */
public record Sample(Instant reportedAt, Instant intervalStart, long sequence, Long energyWh, BigDecimal temperatureC) {

    public Sample {
        Check.nonNull(reportedAt, "reportedAt");
        Check.aligned(intervalStart, "intervalStart");
        Check.nonNegative(sequence, "sequence");
        Check.nonNegativeIfPresent(energyWh, "energyWh");
        Check.temperature(temperatureC);
        if (energyWh == null && temperatureC == null) {
            throw new IllegalArgumentException("sample has no measurement (energyWh and temperatureC are both null)");
        }
    }
}
