package telemetry.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Pins the enum vocabulary to the ADR set, so a rename or a missing flag breaks the build. */
class EnumCompletenessTest {

    @Test
    void qualityFlagsMatchTheAdrs() {
        Set<String> names = Arrays.stream(QualityFlag.values()).map(Enum::name).collect(Collectors.toSet());
        assertThat(names).containsExactlyInAnyOrder(
                "REGISTER_DECREASE", "IMPLAUSIBLE_JUMP", "RATED_POWER_INVALID", "RATED_POWER_CHANGED",
                "TEMPERATURE_OUT_OF_RANGE", "CLOCK_DRIFT", "OUT_OF_ORDER_SEQUENCE", "SEQUENCE_RESET",
                "MISSING_ENERGY", "MISSING_TEMPERATURE");
    }

    @Test
    void validationCodesMatchAdr0005() {
        Set<String> names = Arrays.stream(ValidationCode.values()).map(Enum::name).collect(Collectors.toSet());
        assertThat(names).containsExactlyInAnyOrder(
                "MALFORMED", "MISSING_FIELD", "INVALID_TYPE", "NO_MEASUREMENT", "NEGATIVE_ENERGY",
                "NEGATIVE_SEQUENCE", "FUTURE_TIMESTAMP", "TIMESTAMP_TOO_OLD", "TEMPERATURE_NOT_PHYSICAL");
    }

    @Test
    void sampleOutcomesAndExclusionReasons() {
        assertThat(SampleOutcome.values()).containsExactly(
                SampleOutcome.CREATED, SampleOutcome.DUPLICATE, SampleOutcome.CONFLICT);
        assertThat(ExclusionReason.values()).containsExactly(
                ExclusionReason.SPIKE, ExclusionReason.DIP, ExclusionReason.JUMP);
    }
}
