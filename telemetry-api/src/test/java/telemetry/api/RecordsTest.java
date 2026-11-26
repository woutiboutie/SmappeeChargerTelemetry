package telemetry.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RecordsTest {

    private static final Instant T0 = Instant.parse("2026-11-26T14:00:00Z");
    private static final Instant T1 = Instant.parse("2026-11-26T14:05:00Z");

    @Test
    void revisionFlagsAreImmutableCopies() {
        var flags = EnumSet.of(QualityFlag.CLOCK_DRIFT);
        var sample = new Sample(T0, T0, 1, 100L, null);
        var revision = new Revision("charger-001", 7, T0, 22000, flags, sample);

        flags.add(QualityFlag.SEQUENCE_RESET);

        assertThat(revision.flags()).containsExactly(QualityFlag.CLOCK_DRIFT);
        assertThatThrownBy(() -> revision.flags().add(QualityFlag.SEQUENCE_RESET))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(revision.intervalStart()).isEqualTo(T0);
    }

    @Test
    void revisionRejectsBlankChargerAndNonPositiveRating() {
        var sample = new Sample(T0, T0, 1, 100L, null);
        assertThatThrownBy(() -> new Revision(" ", 1, T0, null, Set.of(), sample))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Revision("c", 1, T0, 0, Set.of(), sample))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readingFlagsNullBecomesEmpty() {
        var reading = new Reading(T0, null, null, null, 1, T0, null);
        assertThat(reading.flags()).isEmpty();
    }

    @Test
    void ingestCountsInvariantHolds() {
        var counts = new IngestCounts(52, 49, 3, 0, 2);
        assertThat(counts.created() + counts.duplicate() + counts.conflict()).isEqualTo(counts.sampleCount());

        assertThatThrownBy(() -> new IngestCounts(52, 49, 2, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IngestCounts(3, 1, 1, 1, 2)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ingestResultSampleListMustMatchCounts() {
        var counts = new IngestCounts(1, 1, 0, 0, 0);
        var sample = new SampleResult(0, T0, 1, SampleOutcome.CREATED, Set.of());
        var result = new IngestResult(9, T0, counts, List.of(sample));
        assertThat(result.samples()).hasSize(1);

        assertThatThrownBy(() -> new IngestResult(9, T0, counts, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ingestRequestCopiesCollections() {
        var samples = new ArrayList<Object>();
        samples.add(Map.of("sequence", 1));
        var charger = new HashMap<String, Object>();
        charger.put("ratedPowerW", 22000);

        var request = new IngestRequest("charger-001", charger, samples);
        samples.clear();
        charger.clear();

        assertThat(request.samples()).hasSize(1);
        assertThat(request.charger()).containsEntry("ratedPowerW", 22000);
        assertThatThrownBy(() -> request.samples().add(Map.of())).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void ingestRequestToleratesJsonNullsAndNonObjectElements() {
        var charger = new HashMap<String, Object>();
        charger.put("ratedPowerW", null);
        charger.put("firmwareVersion", "2.4.1");
        var nested = new HashMap<String, Object>();
        nested.put("energyWh", null);
        var samples = new ArrayList<Object>();
        samples.add(null);
        samples.add(1);
        samples.add("x");
        samples.add(nested);

        var request = new IngestRequest("charger-001", charger, samples);

        assertThat(request.charger()).containsEntry("ratedPowerW", null).containsEntry("firmwareVersion", "2.4.1");
        assertThat(request.samples()).hasSize(4);
        assertThat(request.samples().get(0)).isNull();
        assertThat(request.samples().get(1)).isEqualTo(1);
        assertThat(request.samples().get(2)).isEqualTo("x");
        assertThat(castMap(request.samples().get(3))).containsEntry("energyWh", null);
    }

    @Test
    void ingestRequestCopiesNestedObjectsDeeply() {
        var nested = new HashMap<String, Object>();
        nested.put("energyWh", 100L);
        var samples = new ArrayList<Object>();
        samples.add(nested);

        var request = new IngestRequest("charger-001", null, samples);
        nested.put("energyWh", 999L);

        assertThat(request.charger()).isNull();
        assertThat(castMap(request.samples().get(0))).containsEntry("energyWh", 100L);
        assertThatThrownBy(() -> ((Map<String, Object>) request.samples().get(0)).put("x", 1))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void ingestRequestRejectsNullSampleListAndBlankId() {
        assertThatThrownBy(() -> new IngestRequest("charger-001", null, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new IngestRequest(" ", null, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }

    @Test
    void energyReportCoverageMustMatchRange() {
        var coverage = new Coverage(3, 2, 1);
        var report = new EnergyReport("charger-001", T0, T1.plus(Duration.ofMinutes(5)), T1, 400L, true,
                new ReadingPoint(T0, 100L), new ReadingPoint(T1, 500L), coverage, List.of(), List.of());
        assertThat(report.energyWh()).isEqualTo(400L);

        assertThatThrownBy(() -> new EnergyReport("charger-001", T0, T1, T1, null, false, null, null,
                new Coverage(3, 2, 1), List.of(), List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void coverageInvariant() {
        assertThatThrownBy(() -> new Coverage(145, 139, 5)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void invalidSamplesExceptionCarriesAllErrors() {
        var errors = List.of(
                new SampleError(7, "energyWh", ValidationCode.NEGATIVE_ENERGY, "must be >= 0"),
                new SampleError(31, "timestamp", ValidationCode.FUTURE_TIMESTAMP, "more than 300s ahead"));
        var ex = new InvalidSamplesException(T0, errors);

        assertThat(ex.getErrors()).hasSize(2);
        assertThat(ex.getServerTime()).isEqualTo(T0);
        assertThat(ex.getMessage()).contains("2 invalid sample");
        assertThatThrownBy(() -> new InvalidSamplesException(T0, List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void historyTruncationFlagMustBeConsistent() {
        var sample = new Sample(T0, T0, 1, 100L, null);
        var revision = new Revision("charger-001", 1, T0, null, Set.of(), sample);
        assertThat(new RevisionHistory("charger-001", T0, List.of(revision), 3, true).truncated()).isTrue();
        assertThatThrownBy(() -> new RevisionHistory("charger-001", T0, List.of(revision), 3, false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unavailableExceptionNeedsRetryHint() {
        var ex = new TelemetryUnavailableException("busy", Duration.ofSeconds(5), null);
        assertThat(ex.getRetryAfter()).isEqualTo(Duration.ofSeconds(5));
        assertThatThrownBy(() -> new TelemetryUnavailableException("busy", null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void chargerMetadataRejectsNonPositiveRating() {
        assertThat(new ChargerMetadata(null, "2.4.1").ratedPowerW()).isNull();
        assertThatThrownBy(() -> new ChargerMetadata(-5, null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new ChargerMetadata(null, "x".repeat(64)).firmwareVersion()).hasSize(64);
        assertThatThrownBy(() -> new ChargerMetadata(null, "x".repeat(65))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void temperatureScaleIsEnforcedOnReadings() {
        assertThat(new Reading(T0, null, new BigDecimal("31.50"), null, 1, T0, Set.of()).temperatureC())
                .isEqualByComparingTo("31.5");
        assertThatThrownBy(() -> new Reading(T0, null, new BigDecimal("31.5"), null, 1, T0, Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
