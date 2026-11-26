package telemetry.api;

import java.time.Instant;

/**
 * A reading left out of an energy total (ADR 0007).
 *
 * @param intervalStart label of the excluded reading
 * @param energyWh its register value
 * @param reason why it was excluded
 */
public record EnergyExclusion(Instant intervalStart, long energyWh, ExclusionReason reason) {

    public EnergyExclusion {
        Check.aligned(intervalStart, "intervalStart");
        Check.nonNegative(energyWh, "energyWh");
        Check.nonNull(reason, "reason");
    }
}
