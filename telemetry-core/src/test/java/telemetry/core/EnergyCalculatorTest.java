package telemetry.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import telemetry.api.ExclusionReason;
import telemetry.api.Reading;

class EnergyCalculatorTest {

    private static final Instant BASE = Instant.parse("2026-11-26T15:00:00Z");

    /** A reading at minute offset {@code minutes} from BASE, 5-minute grid. */
    private static Reading reading(int minutes, long energyWh, Integer ratedW) {
        return new Reading(BASE.plusSeconds(minutes * 60L), energyWh, null, ratedW, minutes, BASE, null);
    }

    private static List<Reading> series(Reading... readings) {
        return new ArrayList<>(List.of(readings));
    }

    @Test
    void fewerThanTwoReadingsGiveNoTotal() {
        EnergyCalculator.EnergyComputation none = EnergyCalculator.compute(series());
        EnergyCalculator.EnergyComputation one = EnergyCalculator.compute(series(reading(0, 100, 22_000)));
        assertThat(none.energyWh()).isNull();
        assertThat(one.energyWh()).isNull();
    }

    @Test
    void plainGrowthIsTheDifferenceOfTheRegister() {
        EnergyCalculator.EnergyComputation result = EnergyCalculator.compute(series(
                reading(0, 100_000, 22_000), reading(5, 101_200, 22_000), reading(10, 102_900, 22_000)));
        assertThat(result.energyWh()).isEqualTo(2_900L);
        assertThat(result.resets()).isEmpty();
        assertThat(result.excluded()).isEmpty();
    }

    @Test
    void singleSpikeIsExcludedAndTheBaselineStaysSoNoPhantomResetAppears() {
        EnergyCalculator.EnergyComputation result = EnergyCalculator.compute(series(
                reading(0, 100_000, 22_000), reading(5, 900_000, 22_000), reading(10, 100_400, 22_000)));
        assertThat(result.energyWh()).isEqualTo(400L);
        assertThat(result.resets()).isEmpty();
        assertThat(result.excluded()).singleElement().satisfies(e -> {
            assertThat(e.reason()).isEqualTo(ExclusionReason.SPIKE);
            assertThat(e.intervalStart()).isEqualTo(BASE.plusSeconds(300));
        });
    }

    @Test
    void singleDipIsExcludedAndNotOverCounted() {
        EnergyCalculator.EnergyComputation result = EnergyCalculator.compute(series(
                reading(0, 100_000, 22_000), reading(5, 99_000, 22_000), reading(10, 100_400, 22_000)));
        assertThat(result.energyWh()).isEqualTo(400L);
        assertThat(result.excluded()).singleElement()
                .satisfies(e -> assertThat(e.reason()).isEqualTo(ExclusionReason.DIP));
    }

    @Test
    void counterResetContributesNothingAndIsListed() {
        EnergyCalculator.EnergyComputation result = EnergyCalculator.compute(series(
                reading(0, 1_000_000, 22_000), reading(5, 1_100, 22_000), reading(10, 1_400, 22_000)));
        assertThat(result.energyWh()).isEqualTo(300L);
        assertThat(result.resets()).singleElement().satisfies(r -> {
            assertThat(r.fromWh()).isEqualTo(1_000_000L);
            assertThat(r.toWh()).isEqualTo(1_100L);
            assertThat(r.intervalStart()).isEqualTo(BASE.plusSeconds(300));
        });
        assertThat(result.excluded()).isEmpty();
    }

    @Test
    void implausibleJumpThatPersistsIsExcludedAndTheNewLevelIsTheBaseline() {
        EnergyCalculator.EnergyComputation result = EnergyCalculator.compute(series(
                reading(0, 100_000, 22_000), reading(5, 200_000, 22_000), reading(10, 200_500, 22_000)));
        assertThat(result.energyWh()).isEqualTo(500L);
        assertThat(result.excluded()).singleElement()
                .satisfies(e -> assertThat(e.reason()).isEqualTo(ExclusionReason.JUMP));
    }

    @Test
    void stepAtTheRatedBoundIsAcceptedAndOneWattHourMoreIsNot() {
        // 22 000 W over 5 min allows exactly 1 833.33 Wh: 1 833 is accepted, 1 834 is a jump
        EnergyCalculator.EnergyComputation accepted = EnergyCalculator.compute(series(
                reading(0, 0, 22_000), reading(5, 1_833, 22_000), reading(10, 1_833 + 1_833, 22_000)));
        assertThat(accepted.excluded()).isEmpty();
        assertThat(accepted.energyWh()).isEqualTo(3_666L);

        // 1 834 is over the 5-minute bound and the next reading is over the 10-minute bound too: a real jump
        EnergyCalculator.EnergyComputation jump = EnergyCalculator.compute(series(
                reading(0, 0, 22_000), reading(5, 1_834, 22_000), reading(10, 5_000, 22_000)));
        assertThat(jump.excluded()).isNotEmpty();
        assertThat(jump.excluded().get(0).reason()).isEqualTo(ExclusionReason.JUMP);
    }

    @Test
    void withoutAnyRatingOnlyResetsAreDetected() {
        EnergyCalculator.EnergyComputation result = EnergyCalculator.compute(series(
                reading(0, 100, null), reading(5, 10_000, null), reading(10, 20_000, null)));
        assertThat(result.energyWh()).isEqualTo(19_900L);
        assertThat(result.excluded()).isEmpty();
    }

    @Test
    void theLargerOfTheTwoRatingsBoundsAPair() {
        // 1 500 Wh within 5 minutes: allowed by the 22 kW reading, not by the 11 kW one
        EnergyCalculator.EnergyComputation result = EnergyCalculator.compute(series(
                reading(0, 0, 11_000), reading(5, 1_500, 22_000)));
        assertThat(result.energyWh()).isEqualTo(1_500L);
        assertThat(result.excluded()).isEmpty();
    }
}
