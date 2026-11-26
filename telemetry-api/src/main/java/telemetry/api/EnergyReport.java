package telemetry.api;

import java.time.Instant;
import java.util.List;

/**
 * Energy consumed between two interval labels, derived from the cumulative register (ADR 0007).
 *
 * <p>{@code energyWh} is {@code null} when fewer than two readings exist in the range. That is not zero:
 * nothing can be claimed about consumption.
 *
 * @param chargerId the charger
 * @param from inclusive start label
 * @param to inclusive end label
 * @param asOf point in time the answer is valid for
 * @param energyWh energy in Wh, or {@code null}
 * @param complete true only when readings exist at both {@code from} and {@code to}
 * @param firstReading first reading used, or {@code null}
 * @param lastReading last reading used, or {@code null}
 * @param coverage reading coverage of the range
 * @param resets counter resets detected
 * @param excluded readings excluded from the total
 */
public record EnergyReport(String chargerId, Instant from, Instant to, Instant asOf, Long energyWh,
                           boolean complete, ReadingPoint firstReading, ReadingPoint lastReading,
                           Coverage coverage, List<EnergyReset> resets, List<EnergyExclusion> excluded) {

    public EnergyReport {
        Check.nonBlank(chargerId, "chargerId");
        Check.aligned(from, "from");
        Check.aligned(to, "to");
        if (to.isBefore(from)) {
            throw new IllegalArgumentException("to must not be before from");
        }
        Check.nonNull(asOf, "asOf");
        Check.nonNegative(energyWh == null ? 0 : energyWh, "energyWh");
        Check.nonNull(coverage, "coverage");
        if (coverage.expectedReadings() != (to.getEpochSecond() - from.getEpochSecond()) / Intervals.LENGTH.getSeconds() + 1) {
            throw new IllegalArgumentException("coverage.expectedReadings must equal (to - from) / 5 min + 1");
        }
        resets = Check.copy(resets, "resets");
        excluded = Check.copy(excluded, "excluded");
    }
}
