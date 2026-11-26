package telemetry.simulator;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.random.RandomGenerator;

/** Rolls the configured probability of each fault and counts the faults that fired. */
final class FaultInjector {

    private final Map<Fault, Double> probabilities;
    private final RandomGenerator random;
    private final EnumMap<Fault, Integer> fired = new EnumMap<>(Fault.class);

    FaultInjector(Map<Fault, Double> probabilities, RandomGenerator random) {
        this.probabilities = probabilities;
        this.random = random;
    }

    /** Rolls {@code fault}. A zero probability consumes no randomness. */
    boolean fires(Fault fault) {
        double probability = probabilities.getOrDefault(fault, 0.0);
        if (probability <= 0.0) {
            return false;
        }
        boolean hit = random.nextDouble() < probability;
        if (hit) {
            fired.merge(fault, 1, Integer::sum);
        }
        return hit;
    }

    int firedCount(Fault fault) {
        return fired.getOrDefault(fault, 0);
    }

    Map<Fault, Integer> firedCounts() {
        return Collections.unmodifiableMap(fired);
    }
}
