package telemetry.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class SessionModelTest {

    @Test
    void sessionRampsUpPlateausNearRatingAndTapers() {
        for (long seed = 0; seed < 50; seed++) {
            List<Integer> plan = SessionModel.plan(new Random(seed), 22_000);

            assertThat(plan.size()).isBetween(2 + 6 + 4, 2 + 30 + 4);
            assertThat(plan).allSatisfy(w -> assertThat(w).isBetween(0, 22_000));
            // Ramp is increasing, the taper is decreasing and ends far below the plateau.
            assertThat(plan.get(0)).isLessThan(plan.get(1));
            int last = plan.get(plan.size() - 1);
            int plateauMax = plan.stream().max(Integer::compare).orElseThrow();
            assertThat(last).isLessThan(plateauMax / 5);
            assertThat(plan.get(plan.size() - 2)).isLessThan(plateauMax);
            // The plateau is close to the rating (80 to 97 per cent, with noise).
            assertThat(plateauMax).isBetween(15_000, 22_000);
        }
    }

    @Test
    void energyPerIntervalNeverExceedsTheRatingForFiveMinutes() {
        for (long seed = 0; seed < 20; seed++) {
            List<Integer> plan = SessionModel.plan(new Random(seed), 11_000);
            long maxWh = 11_000L * 5 / 60;
            assertThat(plan).allSatisfy(w -> assertThat(w * 5L / 60).isLessThanOrEqualTo(maxWh));
        }
    }
}
