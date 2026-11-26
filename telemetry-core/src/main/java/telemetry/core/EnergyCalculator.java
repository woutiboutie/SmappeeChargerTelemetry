package telemetry.core;

import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import telemetry.api.EnergyExclusion;
import telemetry.api.EnergyReset;
import telemetry.api.ExclusionReason;
import telemetry.api.Reading;

/**
 * Energy between the first and last reading of a series, derived from the cumulative register (ADR 0007).
 *
 * <p>A baseline walks the series. A reading that is not plausible against the baseline (negative, or above the rated
 * power times the elapsed time) is an outlier when the reading after it returns to the baseline; it is then excluded
 * and the baseline stays. Otherwise a negative step is a counter reset and a too large step a jump; both contribute
 * nothing.
 */
final class EnergyCalculator {

    private EnergyCalculator() {
    }

    /**
     * @param energyWh the total, or null when fewer than two readings exist
     * @param resets counter resets detected
     * @param excluded readings left out of the total
     */
    record EnergyComputation(Long energyWh, List<EnergyReset> resets, List<EnergyExclusion> excluded) {
    }

    /**
     * @param readings readings with energy, ordered by interval ascending
     */
    static EnergyComputation compute(List<Reading> readings) {
        if (readings.size() < 2) {
            return new EnergyComputation(null, List.of(), List.of());
        }
        long total = 0;
        List<EnergyReset> resets = new ArrayList<>();
        List<EnergyExclusion> excluded = new ArrayList<>();
        Reading base = readings.get(0);
        for (int i = 1; i < readings.size(); i++) {
            Reading current = readings.get(i);
            long delta = current.energyWh() - base.energyWh();
            if (accepts(base, current, delta)) {
                total += delta;
                base = current;
                continue;
            }
            if (i + 1 < readings.size()) {
                Reading next = readings.get(i + 1);
                if (accepts(base, next, next.energyWh() - base.energyWh())) {
                    ExclusionReason reason = delta > 0 ? ExclusionReason.SPIKE : ExclusionReason.DIP;
                    excluded.add(new EnergyExclusion(current.intervalStart(), current.energyWh(), reason));
                    continue;
                }
            }
            if (delta < 0) {
                resets.add(new EnergyReset(current.intervalStart(), base.energyWh(), current.energyWh()));
            } else {
                excluded.add(new EnergyExclusion(current.intervalStart(), current.energyWh(), ExclusionReason.JUMP));
            }
            base = current;
        }
        return new EnergyComputation(total, List.copyOf(resets), List.copyOf(excluded));
    }

    /**
     * True when the step is non-negative and within the bound. The bound uses the larger of the two stored ratings;
     * without any rating only the sign is checked.
     */
    private static boolean accepts(Reading base, Reading current, long delta) {
        if (delta < 0) {
            return false;
        }
        Integer rated = null;
        for (Integer candidate : new Integer[] {base.ratedPowerW(), current.ratedPowerW()}) {
            if (candidate != null && (rated == null || candidate > rated)) {
                rated = candidate;
            }
        }
        if (rated == null) {
            return true;
        }
        long elapsedSeconds = Duration.between(base.intervalStart(), current.intervalStart()).getSeconds();
        BigInteger allowed = BigInteger.valueOf(rated).multiply(BigInteger.valueOf(elapsedSeconds));
        return BigInteger.valueOf(delta).multiply(BigInteger.valueOf(3600)).compareTo(allowed) <= 0;
    }
}
