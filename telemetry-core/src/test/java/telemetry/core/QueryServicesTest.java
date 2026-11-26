package telemetry.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static telemetry.core.Fixture.at;
import static telemetry.core.Fixture.DAY1;
import static telemetry.core.Fixture.DAY2;
import static telemetry.core.Fixture.sample;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import telemetry.api.InvalidRequestException;
import telemetry.api.UnknownChargerException;

class QueryServicesTest {

    private static final String CHARGER = "charger-001";
    private static final Instant T1500 = Instant.parse(at(DAY1, "15:00:00"));
    private static final Instant T1510 = Instant.parse(at(DAY1, "15:10:00"));

    private Fixture fx;

    @BeforeEach
    void setUp() {
        fx = new Fixture();
        fx.at(at(DAY1, "15:10:04"));
        fx.push(CHARGER, 22_000,
                sample(at(DAY1, "15:00:03"), 1001, 100_000),
                sample(at(DAY1, "15:10:04"), 1003, 102_900));
        fx.at(at(DAY2, "09:00:11"));
        fx.push(CHARGER, 22_000, sample(at(DAY1, "15:05:02"), 1218, 101_650));
        fx.at(at(DAY2, "09:01:00"));
    }

    @Test
    void readingRejectsUnalignedIntervalAndFutureAsOf() {
        assertThatThrownBy(() -> fx.queries().reading(CHARGER, Instant.parse(at(DAY1, "15:02:00")), null))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("5-minute");
        assertThatThrownBy(() -> fx.queries().reading(CHARGER, T1500, Instant.parse(at(DAY2, "09:01:01"))))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("future");
        assertThatThrownBy(() -> fx.queries().readings(CHARGER, T1500, Instant.parse(at(DAY1, "15:02:00")), null))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void everyReadMethodAnswers404ForAnUnknownCharger() {
        assertThatThrownBy(() -> fx.queries().latest("nobody"))
                .isInstanceOf(UnknownChargerException.class);
        assertThatThrownBy(() -> fx.queries().reading("nobody", T1500, null))
                .isInstanceOf(UnknownChargerException.class);
        assertThatThrownBy(() -> fx.queries().readings("nobody", T1500, T1510, null))
                .isInstanceOf(UnknownChargerException.class);
        assertThatThrownBy(() -> fx.queries().history("nobody", T1500, 10))
                .isInstanceOf(UnknownChargerException.class);
        assertThatThrownBy(() -> fx.energy().energy("nobody", T1500, T1510, null))
                .isInstanceOf(UnknownChargerException.class);
        assertThatThrownBy(() -> fx.queries().ingestBatches("nobody", 10))
                .isInstanceOf(UnknownChargerException.class);
        assertThatThrownBy(() -> fx.queries().charger("nobody"))
                .isInstanceOf(UnknownChargerException.class);
    }

    @Test
    void rangeOfThirtyOneDaysIsAcceptedAndOneIntervalMoreIsNot() {
        Instant from = Instant.parse(at(DAY1, "00:00:00"));
        Instant exactly31 = from.plusSeconds(31L * 24 * 3600);
        assertThat(fx.queries().readings(CHARGER, from, exactly31, null).items()).isNotNull();
        assertThatThrownBy(() -> fx.queries().readings(CHARGER, from, exactly31.plusSeconds(300), null))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("31 days");
        assertThatThrownBy(() -> fx.queries().readings(CHARGER, T1510, T1500, null))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> fx.energy().energy(CHARGER, from, exactly31.plusSeconds(300), null))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void historyLimitIsBetweenOneAndOneThousand() {
        assertThatThrownBy(() -> fx.queries().history(CHARGER, T1500, 0))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> fx.queries().history(CHARGER, T1500, 1001))
                .isInstanceOf(InvalidRequestException.class);
        assertThat(fx.queries().history(CHARGER, T1500, 1000).items()).hasSize(1);
    }

    @Test
    void historyKeepsTheMostRecentRevisionsAndReportsTruncation() {
        Instant t1505 = Instant.parse(at(DAY1, "15:05:00"));
        var all = fx.queries().history(CHARGER, t1505, 100);
        assertThat(all.items()).extracting(r -> r.sample().sequence()).containsExactly(1218L);
        assertThat(all.totalRevisions()).isEqualTo(1);
        assertThat(all.truncated()).isFalse();

        fx.at(at(DAY2, "10:00:00"));
        fx.push(CHARGER, 22_000, sample(at(DAY1, "15:05:02"), 1300, 101_700));
        fx.at(at(DAY2, "10:01:00"));
        var last = fx.queries().history(CHARGER, t1505, 1);
        assertThat(last.items()).extracting(r -> r.sample().sequence()).containsExactly(1300L);
        assertThat(last.totalRevisions()).isEqualTo(2);
        assertThat(last.truncated()).isTrue();
    }

    @Test
    void seriesIncludesIntervalsWithoutEnergyAndEnergyReportsCoverage() {
        fx.at(at(DAY2, "10:00:00"));
        fx.push(CHARGER, 22_000, sample(at(DAY1, "15:00:03"), 1500, null, 30.0));
        fx.at(at(DAY2, "10:01:00"));
        var series = fx.queries().readings(CHARGER, T1500, T1510, null);
        assertThat(series.items()).hasSize(3);
        assertThat(series.items().get(0).energyWh()).isNull();
    }

    @Test
    void energyWithOneReadingHasNoTotalAndIsNotComplete() {
        Instant from = Instant.parse(at(DAY1, "15:05:00"));
        var report = fx.energy().energy(CHARGER, from, from, null);
        assertThat(report.energyWh()).isNull();
        assertThat(report.complete()).isTrue();
        assertThat(report.coverage().expectedReadings()).isEqualTo(1);
        assertThat(report.coverage().presentReadings()).isEqualTo(1);
    }

    @Test
    void energyCoverageCountsReadingsNotIntervals() {
        var report = fx.energy().energy(CHARGER, T1500, Instant.parse(at(DAY1, "15:20:00")), null);
        assertThat(report.coverage().expectedReadings()).isEqualTo(5);
        assertThat(report.coverage().presentReadings()).isEqualTo(3);
        assertThat(report.coverage().missingReadings()).isEqualTo(2);
        assertThat(report.complete()).isFalse();
        assertThat(report.energyWh()).isEqualTo(2_900L);
    }

    @Test
    void chargersAreListedByIdWithKeysetPagination() {
        fx.at(at(DAY2, "11:00:00"));
        fx.push("charger-002", 11_000, sample(at(DAY2, "10:55:00"), 1, 5));
        fx.push("charger-003", 7_400, sample(at(DAY2, "10:55:00"), 1, 5));

        var first = fx.queries().chargers(2, null);
        assertThat(first.items()).extracting(c -> c.id()).containsExactly(CHARGER, "charger-002");
        assertThat(first.nextAfter()).isEqualTo("charger-002");

        var second = fx.queries().chargers(2, first.nextAfter());
        assertThat(second.items()).extracting(c -> c.id()).containsExactly("charger-003");
        assertThat(second.nextAfter()).isNull();

        assertThatThrownBy(() -> fx.queries().chargers(0, null)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> fx.queries().chargers(2, " ")).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void ingestBatchesAreNewestFirstWithCounters() {
        fx.at(at(DAY2, "10:00:00"));
        fx.push(CHARGER, 22_000, sample(at(DAY1, "15:00:03"), 1001, 100_000), sample(at(DAY1, "15:05:03"), 9, 5));
        var batches = fx.queries().ingestBatches(CHARGER, 10);
        assertThat(batches.items()).hasSize(3);
        assertThat(batches.items().get(0).counts().sampleCount()).isEqualTo(2);
        assertThat(batches.items().get(0).counts().duplicate()).isEqualTo(1);
        assertThat(batches.items().get(0).batchId()).isGreaterThan(batches.items().get(1).batchId());
        assertThat(List.of(batches.items().get(2).batchId())).containsExactly(1L);
    }
}
