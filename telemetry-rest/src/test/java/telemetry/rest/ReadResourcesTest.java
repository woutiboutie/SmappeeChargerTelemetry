package telemetry.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static telemetry.rest.JsonSupport.fieldNames;
import static telemetry.rest.JsonSupport.json;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import javax.ws.rs.core.Response;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import telemetry.api.ChargerInfo;
import telemetry.api.ChargerPage;
import telemetry.api.Coverage;
import telemetry.api.EnergyReport;
import telemetry.api.EnergyService;
import telemetry.api.IngestBatch;
import telemetry.api.IngestBatchList;
import telemetry.api.IngestCounts;
import telemetry.api.LatestReading;
import telemetry.api.QualityFlag;
import telemetry.api.Reading;
import telemetry.api.ReadingAt;
import telemetry.api.ReadingQueryService;
import telemetry.api.ReadingSeries;
import telemetry.api.RevisionHistory;
import telemetry.api.UnknownChargerException;

/** Resource behaviour against mocked services: parameters, defaults, status codes and body shapes. */
class ReadResourcesTest {

    private static final String CHARGER = "charger-001";
    private static final Instant T14 = Instant.parse("2026-11-26T14:00:00Z");
    private static final Instant T1505 = Instant.parse("2026-11-26T15:05:00Z");

    private ReadingQueryService queries;
    private EnergyService energy;
    private ChargerResource chargers;
    private ReadingResource readings;
    private EnergyResource energyResource;

    @BeforeEach
    void setUp() {
        queries = mock(ReadingQueryService.class);
        energy = mock(EnergyService.class);
        chargers = new ChargerResource();
        chargers.queries = queries;
        readings = new ReadingResource();
        readings.queries = queries;
        energyResource = new EnergyResource();
        energyResource.energy = energy;
    }

    private static Reading reading(Instant interval, long energyWh) {
        return new Reading(interval, energyWh, new BigDecimal("31.50"), 22000, 18234L,
                Instant.parse("2026-11-26T14:00:03.218114Z"), EnumSet.noneOf(QualityFlag.class));
    }

    @Test
    void latestWithoutDataAnswers200WithNullReading() throws Exception {
        when(queries.latest(CHARGER)).thenReturn(
                new LatestReading(CHARGER, Instant.parse("2026-11-26T14:00:03Z"), null, 0));

        Response response = readings.latest(CHARGER);

        assertThat(response.getStatus()).isEqualTo(200);
        var node = json(response.getEntity());
        assertThat(fieldNames(node)).containsExactlyInAnyOrder("chargerId", "lastPushAt", "reading");
        assertThat(node.get("reading").isNull()).isTrue();
    }

    @Test
    void latestWithReadingCarriesRevisionCount() throws Exception {
        when(queries.latest(CHARGER)).thenReturn(
                new LatestReading(CHARGER, Instant.parse("2026-11-26T14:00:03Z"), reading(T14, 1564630L), 1));

        var node = json(readings.latest(CHARGER).getEntity());

        assertThat(node.get("reading").get("energyWh").asLong()).isEqualTo(1564630L);
        assertThat(node.get("reading").get("revisionCount").asInt()).isEqualTo(1);
        assertThat(node.get("reading").get("sourceSequence").asLong()).isEqualTo(18234L);
    }

    @Test
    void readingAtWithoutAsOfPassesNullSoTheServiceUsesNow() throws Exception {
        when(queries.reading(CHARGER, T14, null)).thenReturn(
                new ReadingAt(CHARGER, Instant.parse("2026-11-26T15:00:00Z"), reading(T14, 100L)));

        Response response = readings.one(CHARGER, "2026-11-26T14:00:00Z", null);

        verify(queries).reading(CHARGER, T14, null);
        var node = json(response.getEntity());
        assertThat(node.get("asOf").asText()).isEqualTo("2026-11-26T15:00:00Z");
        assertThat(node.get("reading").get("intervalStart").asText()).isEqualTo("2026-11-26T14:00:00Z");
    }

    @Test
    void readingAtWithOffsetAsOfIsConvertedToInstant() {
        when(queries.reading(any(), any(), any())).thenReturn(new ReadingAt(CHARGER, T14, null));

        readings.one(CHARGER, "2026-11-26T14:00:00+01:00", "2026-11-26T13:00:00+00:00");

        verify(queries).reading(CHARGER, Instant.parse("2026-11-26T13:00:00Z"), Instant.parse("2026-11-26T13:00:00Z"));
    }

    @Test
    void knownChargerWithoutDataIsNullReading() throws Exception {
        when(queries.reading(CHARGER, T14, null)).thenReturn(new ReadingAt(CHARGER, T14, null));

        var node = json(readings.one(CHARGER, "2026-11-26T14:00:00Z", null).getEntity());

        assertThat(fieldNames(node)).containsExactlyInAnyOrder("chargerId", "asOf", "reading");
        assertThat(node.get("reading").isNull()).isTrue();
    }

    @Test
    void seriesRequiresFromAndToAndEchoesAsOf() throws Exception {
        when(queries.readings(CHARGER, T14, T1505, null)).thenReturn(
                new ReadingSeries(CHARGER, T14, T1505, T1505, List.of(reading(T14, 100L))));

        var node = json(readings.series(CHARGER, "2026-11-26T14:00:00Z", "2026-11-26T15:05:00Z", null).getEntity());

        assertThat(fieldNames(node)).containsExactlyInAnyOrder("chargerId", "from", "to", "asOf", "items");
        assertThat(node.get("items").get(0).get("energyWh").asLong()).isEqualTo(100L);
        assertThatThrownBy(() -> readings.series(CHARGER, null, "2026-11-26T15:05:00Z", null))
                .isInstanceOfSatisfying(ProblemException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(400);
                    assertThat(e.getMessage()).contains("'from'");
                });
        assertThatThrownBy(() -> readings.series(CHARGER, "2026-11-26T14:00:00Z", null, null))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.getStatus()).isEqualTo(400));
    }

    @Test
    void plusThatArrivedAsSpaceIsExplainedNotGuessed() {
        assertThatThrownBy(() -> readings.series(CHARGER, "2026-11-26T14:00:00 01:00", "2026-11-26T15:05:00Z", null))
                .isInstanceOfSatisfying(ProblemException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(400);
                    assertThat(e.getMessage()).contains("%2B");
                });
        verifyNoInteractions(queries);
    }

    @Test
    void historyDefaultsLimitTo100AndReturnsTruncationInfo() throws Exception {
        when(queries.history(CHARGER, T1505, 100)).thenReturn(
                new RevisionHistory(CHARGER, T1505, List.of(), 3, true));
        when(queries.history(CHARGER, T1505, 1000)).thenReturn(
                new RevisionHistory(CHARGER, T1505, List.of(), 0, false));

        var node = json(readings.history(CHARGER, "2026-11-26T15:05:00Z", null).getEntity());
        assertThat(fieldNames(node)).containsExactlyInAnyOrder("chargerId", "intervalStart", "items", "totalRevisions",
                "truncated");
        assertThat(node.get("totalRevisions").asLong()).isEqualTo(3L);
        assertThat(node.get("truncated").asBoolean()).isTrue();

        readings.history(CHARGER, "2026-11-26T15:05:00Z", "1000");
        verify(queries).history(CHARGER, T1505, 1000);
    }

    @Test
    void historyRejectsOutOfRangeLimit() {
        assertThatThrownBy(() -> readings.history(CHARGER, "2026-11-26T15:05:00Z", "1001"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.getStatus()).isEqualTo(400));
        verifyNoInteractions(queries);
    }

    @Test
    void malformedChargerIdIsNotFoundOnReads() {
        assertThatThrownBy(() -> readings.latest("bad id"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.getStatus()).isEqualTo(404));
        assertThatThrownBy(() -> chargers.one("bad id"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.getStatus()).isEqualTo(404));
        verifyNoInteractions(queries);
    }

    @Test
    void unknownChargerPropagatesToTheMapper() {
        when(queries.latest("ghost")).thenThrow(new UnknownChargerException("ghost"));

        assertThatThrownBy(() -> readings.latest("ghost")).isInstanceOf(UnknownChargerException.class);
    }

    @Test
    void energyPassesAsOfThroughAndMatchesAdr0007Shape() throws Exception {
        var report = new EnergyReport(CHARGER, Instant.parse("2026-11-26T00:00:00Z"),
                Instant.parse("2026-11-26T12:00:00Z"), Instant.parse("2026-11-26T15:42:10Z"), 41350L, false, null,
                null, new Coverage(145, 139, 6), List.of(), List.of());
        when(energy.energy(CHARGER, Instant.parse("2026-11-26T00:00:00Z"), Instant.parse("2026-11-26T12:00:00Z"),
                Instant.parse("2026-11-26T15:42:10Z"))).thenReturn(report);

        var node = json(energyResource.energy(CHARGER, "2026-11-26T00:00:00Z", "2026-11-26T12:00:00Z",
                "2026-11-26T15:42:10Z").getEntity());

        assertThat(node.get("energyWh").asLong()).isEqualTo(41350L);
        assertThat(node.get("coverage").get("expectedReadings").asInt()).isEqualTo(145);
        assertThatThrownBy(() -> energyResource.energy(CHARGER, "2026-11-26T00:00:00Z", null, null))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.getStatus()).isEqualTo(400));
    }

    @Test
    void chargerListIsKeysetPaginated() throws Exception {
        var info = new ChargerInfo("charger-001", 22000, null, "2.4.1", T14);
        when(queries.chargers(anyInt(), isNull())).thenReturn(new ChargerPage(List.of(info), "charger-001"));

        var node = json(chargers.list(null, null).getEntity());

        assertThat(fieldNames(node)).containsExactlyInAnyOrder("items", "nextAfter");
        assertThat(node.get("nextAfter").asText()).isEqualTo("charger-001");
        assertThat(node.get("items").get(0).get("chargerId").asText()).isEqualTo("charger-001");
        assertThat(node.get("items").get(0).get("ratedPowerChangedAt").isNull()).isTrue();
        verify(queries).chargers(100, null);
    }

    @Test
    void chargerListRejectsBadLimit() {
        assertThatThrownBy(() -> chargers.list("0", null))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.getStatus()).isEqualTo(400));
    }

    @Test
    void singleChargerIsFlatWithChargerId() throws Exception {
        when(queries.charger(CHARGER)).thenReturn(new ChargerInfo(CHARGER, 22000, null, null, null));

        var node = json(chargers.one(CHARGER).getEntity());

        assertThat(fieldNames(node)).containsExactlyInAnyOrder("chargerId", "ratedPowerW", "ratedPowerChangedAt",
                "firmwareVersion", "lastPushAt");
    }

    @Test
    void ingestBatchesAreNewestFirstWithFlatCounts() throws Exception {
        var batch = new IngestBatch(9L, T1505, new IngestCounts(52, 49, 3, 0, 2));
        when(queries.ingestBatches(CHARGER, 100)).thenReturn(new IngestBatchList(CHARGER, List.of(batch)));

        var node = json(chargers.ingestBatches(CHARGER, null).getEntity());

        assertThat(fieldNames(node)).containsExactlyInAnyOrder("chargerId", "items");
        var item = node.get("items").get(0);
        assertThat(item.get("batchId").asLong()).isEqualTo(9L);
        assertThat(item.get("sampleCount").asInt()).isEqualTo(52);
        assertThat(item.get("duplicate").asInt()).isEqualTo(3);
        assertThat(item.get("flagged").asInt()).isEqualTo(2);
    }
}
