package telemetry.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import telemetry.api.Sample;
import telemetry.api.SampleError;
import telemetry.api.ValidationCode;

class SampleValidatorTest {

    private static final Instant NOW = Instant.parse("2026-11-26T12:00:00Z");
    private static final ValidationSettings SETTINGS = ValidationSettings.defaults();

    private static Map<String, Object> valid() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("timestamp", "2026-11-26T11:58:00Z");
        m.put("sequence", 7L);
        m.put("energyWh", 1000L);
        m.put("temperatureC", 30.0);
        return m;
    }

    private static SampleValidator.ValidationResult validate(Object... samples) {
        return SampleValidator.validate(java.util.Arrays.asList(samples), NOW, SETTINGS);
    }

    private static List<ValidationCode> codes(SampleValidator.ValidationResult result) {
        List<ValidationCode> codes = new ArrayList<>();
        for (SampleError error : result.errors()) {
            codes.add(error.code());
        }
        return codes;
    }

    @Test
    void acceptsValidSampleAndNormalisesTemperatureToScaleTwo() {
        Map<String, Object> m = valid();
        m.put("temperatureC", new BigDecimal("31.456"));
        SampleValidator.ValidationResult result = validate(m);

        assertThat(result.errors()).isEmpty();
        Sample sample = result.samples().get(0);
        assertThat(sample.temperatureC()).isEqualByComparingTo("31.46");
        assertThat(sample.temperatureC().scale()).isEqualTo(2);
        assertThat(sample.energyWh()).isEqualTo(1000L);
        assertThat(sample.sequence()).isEqualTo(7L);
    }

    @Test
    void snapsToNearestFiveMinutesHalfUp() {
        assertThat(SampleValidator.snap(Instant.parse("2026-11-26T14:02:29.999Z")))
                .isEqualTo(Instant.parse("2026-11-26T14:00:00Z"));
        assertThat(SampleValidator.snap(Instant.parse("2026-11-26T14:02:30Z")))
                .isEqualTo(Instant.parse("2026-11-26T14:05:00Z"));
        assertThat(SampleValidator.snap(Instant.parse("2026-11-26T14:07:45Z")))
                .isEqualTo(Instant.parse("2026-11-26T14:10:00Z"));
        assertThat(SampleValidator.snap(Instant.parse("2026-11-26T14:07:20Z")))
                .isEqualTo(Instant.parse("2026-11-26T14:05:00Z"));
        assertThat(SampleValidator.snap(Instant.parse("2026-11-26T14:57:30Z")))
                .isEqualTo(Instant.parse("2026-11-26T15:00:00Z"));
    }

    @Test
    void keepsRawTimestampAndSnapsIntervalStart() {
        Map<String, Object> m = valid();
        m.put("timestamp", "2026-11-26T11:58:20+00:00");
        Sample sample = validate(m).samples().get(0);

        assertThat(sample.reportedAt()).isEqualTo(Instant.parse("2026-11-26T11:58:20Z"));
        assertThat(sample.intervalStart()).isEqualTo(Instant.parse("2026-11-26T12:00:00Z"));
    }

    @Test
    void offsetsAreConvertedToUtc() {
        Map<String, Object> m = valid();
        m.put("timestamp", "2026-11-26T13:00:00+01:00");
        assertThat(validate(m).samples().get(0).reportedAt()).isEqualTo(Instant.parse("2026-11-26T12:00:00Z"));
    }

    @Test
    void reportsEveryProblemOfEverySampleWithIndexAndField() {
        Map<String, Object> noTimestamp = valid();
        noTimestamp.remove("timestamp");
        Map<String, Object> badEnergy = valid();
        badEnergy.put("energyWh", "abc");
        SampleValidator.ValidationResult result = validate(valid(), noTimestamp, badEnergy);

        assertThat(result.samples()).hasSize(1);
        assertThat(result.errors()).extracting(SampleError::index, SampleError::field, SampleError::code)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(1, "timestamp", ValidationCode.MISSING_FIELD),
                        org.assertj.core.groups.Tuple.tuple(2, "energyWh", ValidationCode.INVALID_TYPE));
    }

    @Test
    void missingSequenceIsMissingField() {
        Map<String, Object> m = valid();
        m.remove("sequence");
        SampleValidator.ValidationResult result = validate(m);
        assertThat(result.errors()).singleElement().satisfies(e -> {
            assertThat(e.code()).isEqualTo(ValidationCode.MISSING_FIELD);
            assertThat(e.field()).isEqualTo("sequence");
        });
    }

    @Test
    void nonObjectSampleIsInvalidTypeWithoutField() {
        SampleValidator.ValidationResult result = validate("not an object", null, valid());
        assertThat(result.errors()).extracting(SampleError::index, SampleError::field, SampleError::code)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(0, null, ValidationCode.INVALID_TYPE),
                        org.assertj.core.groups.Tuple.tuple(1, null, ValidationCode.INVALID_TYPE));
    }

    @Test
    void wrongTypesAreInvalidType() {
        Map<String, Object> timestampNoOffset = valid();
        timestampNoOffset.put("timestamp", "2026-11-26T11:58:00");
        Map<String, Object> fractionalSequence = valid();
        fractionalSequence.put("sequence", new BigDecimal("1.5"));
        Map<String, Object> hugeSequence = valid();
        hugeSequence.put("sequence", new BigInteger("99999999999999999999"));
        Map<String, Object> stringTemperature = valid();
        stringTemperature.put("temperatureC", "31");
        Map<String, Object> booleanEnergy = valid();
        booleanEnergy.put("energyWh", true);

        assertThat(codes(validate(timestampNoOffset))).containsExactly(ValidationCode.INVALID_TYPE);
        assertThat(codes(validate(fractionalSequence))).containsExactly(ValidationCode.INVALID_TYPE);
        assertThat(codes(validate(hugeSequence))).containsExactly(ValidationCode.INVALID_TYPE);
        assertThat(codes(validate(stringTemperature))).containsExactly(ValidationCode.INVALID_TYPE);
        assertThat(codes(validate(booleanEnergy))).containsExactly(ValidationCode.INVALID_TYPE);
    }

    @Test
    void acceptsAnyIntegralNumberSubtype() {
        Map<String, Object> m = valid();
        m.put("energyWh", new BigInteger("123"));
        m.put("sequence", Integer.valueOf(9));
        m.put("temperatureC", Integer.valueOf(20));
        SampleValidator.ValidationResult result = validate(m);
        assertThat(result.errors()).isEmpty();
        assertThat(result.samples().get(0).energyWh()).isEqualTo(123L);
        assertThat(result.samples().get(0).sequence()).isEqualTo(9L);
    }

    @Test
    void noMeasurementWhenBothValuesAbsent() {
        Map<String, Object> m = valid();
        m.remove("energyWh");
        m.remove("temperatureC");
        assertThat(codes(validate(m))).containsExactly(ValidationCode.NO_MEASUREMENT);
    }

    @Test
    void energyOnlyAndTemperatureOnlySamplesAreValid() {
        Map<String, Object> energyOnly = valid();
        energyOnly.remove("temperatureC");
        Map<String, Object> temperatureOnly = valid();
        temperatureOnly.remove("energyWh");

        assertThat(validate(energyOnly).errors()).isEmpty();
        assertThat(validate(temperatureOnly).errors()).isEmpty();
    }

    @Test
    void negativeEnergyAndSequenceAreRejected() {
        Map<String, Object> energy = valid();
        energy.put("energyWh", -1L);
        Map<String, Object> sequence = valid();
        sequence.put("sequence", -1L);

        assertThat(codes(validate(energy))).containsExactly(ValidationCode.NEGATIVE_ENERGY);
        assertThat(codes(validate(sequence))).containsExactly(ValidationCode.NEGATIVE_SEQUENCE);
    }

    @Test
    void futureTimestampBeyondToleranceIsRejectedButWithinToleranceIsNot() {
        Map<String, Object> beyond = valid();
        beyond.put("timestamp", "2026-11-26T12:05:01Z");
        Map<String, Object> within = valid();
        within.put("timestamp", "2026-11-26T12:05:00Z");

        assertThat(codes(validate(beyond))).containsExactly(ValidationCode.FUTURE_TIMESTAMP);
        assertThat(validate(within).errors()).isEmpty();
    }

    @Test
    void timestampOlderThanMaximumAgeIsRejected() {
        Map<String, Object> old = valid();
        old.put("timestamp", "1970-01-01T00:00:00Z");
        Map<String, Object> ninetyDays = valid();
        ninetyDays.put("timestamp", "2026-08-28T12:00:00Z");
        Map<String, Object> ninetyOneDays = valid();
        ninetyOneDays.put("timestamp", "2026-08-27T11:59:59Z");

        assertThat(codes(validate(old))).containsExactly(ValidationCode.TIMESTAMP_TOO_OLD);
        assertThat(validate(ninetyDays).errors()).isEmpty();
        assertThat(codes(validate(ninetyOneDays))).containsExactly(ValidationCode.TIMESTAMP_TOO_OLD);
    }

    @Test
    void temperatureOutsidePhysicalRangeIsRejectedAndTheBoundsAreInclusive() {
        Map<String, Object> hot = valid();
        hot.put("temperatureC", 1000.01);
        Map<String, Object> cold = valid();
        cold.put("temperatureC", -273.16);
        Map<String, Object> limit = valid();
        limit.put("temperatureC", 1000.0);

        assertThat(codes(validate(hot))).containsExactly(ValidationCode.TEMPERATURE_NOT_PHYSICAL);
        assertThat(codes(validate(cold))).containsExactly(ValidationCode.TEMPERATURE_NOT_PHYSICAL);
        assertThat(validate(limit).errors()).isEmpty();
    }

    @Test
    void nonFiniteTemperatureIsInvalidType() {
        Map<String, Object> m = valid();
        m.put("temperatureC", Double.NaN);
        assertThat(codes(validate(m))).containsExactly(ValidationCode.INVALID_TYPE);
    }

    @Test
    void dependentChecksAreSkippedWhenTheFieldIsBroken() {
        Map<String, Object> m = valid();
        m.put("timestamp", 12345);
        m.put("energyWh", "x");
        // only the type errors, no FUTURE/TOO_OLD for an unusable timestamp and no NO_MEASUREMENT
        assertThat(codes(validate(m))).containsExactly(ValidationCode.INVALID_TYPE, ValidationCode.INVALID_TYPE);
    }

    @Test
    @Timeout(value = 1)
    void extremeExponentTemperatureIsRoundedWithoutRescalingAndRejectedWhenHot() {
        Map<String, Object> tiny = valid();
        tiny.put("temperatureC", new BigDecimal("1e-100000000"));
        Map<String, Object> negativeTiny = valid();
        negativeTiny.put("temperatureC", new BigDecimal("-1e-100000000"));
        Map<String, Object> huge = valid();
        huge.put("temperatureC", new BigDecimal("1e100000000"));
        Map<String, Object> hugeNegative = valid();
        hugeNegative.put("temperatureC", new BigDecimal("-1e100000000"));

        SampleValidator.ValidationResult tinyResult = validate(tiny);
        assertThat(tinyResult.errors()).isEmpty();
        assertThat(tinyResult.samples().get(0).temperatureC()).isEqualByComparingTo("0.00");
        assertThat(tinyResult.samples().get(0).temperatureC().scale()).isEqualTo(2);
        assertThat(validate(negativeTiny).errors()).isEmpty();
        assertThat(codes(validate(huge))).containsExactly(ValidationCode.TEMPERATURE_NOT_PHYSICAL);
        assertThat(codes(validate(hugeNegative))).containsExactly(ValidationCode.TEMPERATURE_NOT_PHYSICAL);
    }

    @Test
    @Timeout(value = 1)
    void temperatureRoundingEdgesStayExact() {
        Map<String, Object> justBelowHalfCent = valid();
        justBelowHalfCent.put("temperatureC", new BigDecimal("0.004"));
        Map<String, Object> halfCent = valid();
        halfCent.put("temperatureC", new BigDecimal("0.005"));
        Map<String, Object> roundsUpToLimit = valid();
        roundsUpToLimit.put("temperatureC", new BigDecimal("1000.004"));
        Map<String, Object> roundsDownBelowLimit = valid();
        roundsDownBelowLimit.put("temperatureC", new BigDecimal("1000.001"));
        Map<String, Object> beyondLimit = valid();
        beyondLimit.put("temperatureC", new BigDecimal("1000.01"));

        assertThat(validate(justBelowHalfCent).samples().get(0).temperatureC()).isEqualByComparingTo("0.00");
        assertThat(validate(halfCent).samples().get(0).temperatureC()).isEqualByComparingTo("0.01");
        assertThat(validate(roundsUpToLimit).errors()).isEmpty();
        assertThat(validate(roundsDownBelowLimit).errors()).isEmpty();
        assertThat(codes(validate(beyondLimit))).containsExactly(ValidationCode.TEMPERATURE_NOT_PHYSICAL);
    }
}
