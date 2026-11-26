package telemetry.api;

import java.time.Instant;

/** Energy consumed over a range, derived from the cumulative register (ADR 0007). */
public interface EnergyService {

    /**
     * Computes energy between labels {@code from} and {@code to} as believed at {@code asOf}.
     *
     * @param chargerId the charger
     * @param from inclusive start label, on a 5-minute boundary
     * @param to inclusive end label, on a 5-minute boundary, at most 31 days after {@code from}
     * @param asOf point in time, or {@code null} for now; not in the future
     * @return the report; {@code energyWh} is null when fewer than two readings exist
     * @throws UnknownChargerException the charger has never pushed
     * @throws InvalidRequestException the arguments are out of range
     */
    EnergyReport energy(String chargerId, Instant from, Instant to, Instant asOf);
}
