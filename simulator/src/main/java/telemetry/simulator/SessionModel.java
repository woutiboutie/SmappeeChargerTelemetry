package telemetry.simulator;

import java.util.ArrayList;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * Charging sessions as a plan of watts per 5-minute interval: ramp up, plateau near the rated power, taper.
 * An idle charger has no plan.
 */
final class SessionModel {

    /** Chance per idle interval that a new session starts (about one session every 2.5 hours). */
    static final double START_PROBABILITY = 0.03;

    private static final double[] TAPER = {0.6, 0.35, 0.15, 0.05};

    private SessionModel() {
    }

    /** Plans one session for a charger of the given rating. No entry exceeds the rating. */
    static List<Integer> plan(RandomGenerator random, int ratedPowerW) {
        double plateau = ratedPowerW * (0.80 + 0.17 * random.nextDouble());
        List<Integer> plan = new ArrayList<>();
        // Ramp: two intervals, one third and two thirds of the plateau.
        plan.add((int) Math.round(plateau / 3));
        plan.add((int) Math.round(2 * plateau / 3));
        // Plateau: 30 to 150 minutes near the plateau, with a little noise.
        int plateauIntervals = 6 + random.nextInt(25);
        for (int i = 0; i < plateauIntervals; i++) {
            double watts = plateau * (1 + 0.01 * random.nextGaussian());
            plan.add((int) Math.min(ratedPowerW, Math.round(watts)));
        }
        // Taper: the charger slows down as the battery fills.
        for (double fraction : TAPER) {
            plan.add((int) Math.round(plateau * fraction));
        }
        return plan;
    }
}
