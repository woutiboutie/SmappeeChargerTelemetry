package telemetry.api;

import java.time.Instant;

/**
 * A counter reset detected in an energy range (ADR 0007). The pair contributes nothing to the total.
 *
 * @param intervalStart label of the reading that dropped
 * @param fromWh baseline register value before the reset
 * @param toWh register value after the reset
 */
public record EnergyReset(Instant intervalStart, long fromWh, long toWh) {

    public EnergyReset {
        Check.aligned(intervalStart, "intervalStart");
        Check.nonNegative(fromWh, "fromWh");
        Check.nonNegative(toWh, "toWh");
    }
}
