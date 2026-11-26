package telemetry.api;

import java.time.Instant;

/**
 * A register value at one interval label, used for the first and last reading of an energy report.
 *
 * @param intervalStart the interval label
 * @param energyWh the register value
 */
public record ReadingPoint(Instant intervalStart, long energyWh) {

    public ReadingPoint {
        Check.aligned(intervalStart, "intervalStart");
        Check.nonNegative(energyWh, "energyWh");
    }
}
