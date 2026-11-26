package telemetry.store.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import telemetry.api.IngestBatch;
import telemetry.api.IngestCounts;
import telemetry.api.QualityFlag;
import telemetry.api.Reading;
import telemetry.api.Revision;
import telemetry.api.Sample;
import telemetry.api.TelemetryUnavailableException;
import telemetry.spi.ChargerSnapshot;
import telemetry.spi.ChargerTransaction;
import telemetry.spi.ChargerUpdate;

/** The store against a real MySQL 8.4 (Testcontainers), schema from db/init/001-schema.sql. */
class JdbcSampleStoreIT {

    /** Day of the worked example (architecture section 4); the store only ever sees these as data. */
    private static final Instant DAY = Instant.parse("2026-11-26T00:00:00Z");
    private static final int RATED_W = 22_000;

    private static TimeZone previousDefault;
    private static DataSource dataSource;
    private static JdbcSampleStore store;
    private static JdbcChargerRegistry registry;

    @BeforeAll
    static void setUp() {
        // The JVM runs in a zone that is neither UTC nor a whole-hour offset: every conversion must still be exact.
        previousDefault = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"));
        dataSource = MysqlContainerSupport.dataSource();
        store = new JdbcSampleStore();
        MysqlContainerSupport.injectDataSource(store, dataSource);
        registry = new JdbcChargerRegistry();
        MysqlContainerSupport.injectDataSource(registry, dataSource);
    }

    @AfterAll
    static void tearDown() {
        TimeZone.setDefault(previousDefault);
    }

    // ---------------------------------------------------------------- worked example (architecture section 4)

    @Test
    void workedExampleBeliefHistoryAndBatchCounters() {
        String charger = MysqlContainerSupport.newChargerId("wx");

        Pushed day1 = push(charger, List.of(
                sample(at(15, 0), 1001, 100_000L),
                sample(at(15, 5), 1002, 101_200L),
                sample(at(15, 10), 1003, 102_900L)), 0);
        // Reconnect: 52 samples arrive, 3 of them already stored (duplicates), 49 are new.
        List<Sample> reconnect = new ArrayList<>();
        for (int i = 0; i < 49; i++) {
            reconnect.add(sample(at(15, 15).plus(Duration.ofMinutes(5L * i)), 1004 + i, 103_000L + 100L * i));
        }
        Pushed replay = push(charger, reconnect, 3);
        // Day 2 correction of 15:05 (new sequence, same interval).
        Pushed correction = push(charger, List.of(sample(at(15, 5), 1218, 101_650L)), 0);

        assertThat(day1.recordedAt()).isBefore(replay.recordedAt());
        assertThat(replay.recordedAt()).isBefore(correction.recordedAt());

        Instant now = Instant.now().plus(Duration.ofDays(1));
        // "GET .../readings/15:05" = belief now -> the correction.
        assertThat(store.belief(charger, at(15, 5), now)).hasValueSatisfying(r -> {
            assertThat(r.energyWh()).isEqualTo(101_650L);
            assertThat(r.sourceSequence()).isEqualTo(1218L);
            assertThat(r.recordedAt()).isEqualTo(correction.recordedAt());
        });
        // "...?asOf=" the first push's recording time -> the original value (row 2).
        assertThat(store.belief(charger, at(15, 5), day1.recordedAt())).hasValueSatisfying(r -> {
            assertThat(r.energyWh()).isEqualTo(101_200L);
            assertThat(r.sourceSequence()).isEqualTo(1002L);
        });
        // Before anything was recorded for the charger.
        assertThat(store.belief(charger, at(15, 5), day1.recordedAt().minus(1, ChronoUnit.MICROS))).isEmpty();

        // "/readings/15:05/history": both revisions, oldest first; the count is independent of the limit.
        assertThat(store.recentRevisions(charger, at(15, 5), 10))
                .extracting(r -> r.sample().sequence()).containsExactly(1002L, 1218L);
        assertThat(store.recentRevisions(charger, at(15, 5), 1))
                .extracting(r -> r.sample().sequence()).containsExactly(1218L);
        assertThat(store.countRevisions(charger, at(15, 5))).isEqualTo(2);
        assertThat(store.countRevisions(charger, at(15, 0))).isEqualTo(1);
        assertThat(store.countRevisions(charger, at(3, 0))).isZero();

        // "/ingest-batches": newest first, the replay shows 3 duplicates that were not stored.
        List<IngestBatch> batches = store.recentBatches(charger, 10);
        assertThat(batches).extracting(IngestBatch::batchId)
                .containsExactly(correction.batchId(), replay.batchId(), day1.batchId());
        assertThat(batches.get(1).counts()).isEqualTo(new IngestCounts(52, 49, 3, 0, 0));
        assertThat(batches.get(2).counts()).isEqualTo(new IngestCounts(3, 3, 0, 0, 0));
        assertThat(store.recentBatches(charger, 2)).hasSize(2);

        // Energy range: the belief series, as of now and as of the first push.
        assertThat(store.beliefSeries(charger, at(15, 0), at(15, 10), now))
                .extracting(Reading::energyWh).containsExactly(100_000L, 101_650L, 102_900L);
        assertThat(store.beliefSeries(charger, at(15, 0), at(15, 10), replay.recordedAt().minusMillis(1)))
                .extracting(Reading::energyWh).containsExactly(100_000L, 101_200L, 102_900L);
        assertThat(store.beliefSeries(charger, at(15, 10), at(15, 0), now)).isEmpty();

        // Latest reading: the newest push that stored something, and its interval.
        assertThat(store.latestRevision(charger)).hasValueSatisfying(r -> {
            assertThat(r.sample().sequence()).isEqualTo(1218L);
            assertThat(r.recordedAt()).isEqualTo(correction.recordedAt());
        });
        assertThat(registry.find(charger)).hasValueSatisfying(info ->
                assertThat(info.lastPushAt()).isEqualTo(correction.recordedAt()));
    }

    @Test
    void duplicateOnlyPushMovesLastPushButNotLatestReading() {
        String charger = MysqlContainerSupport.newChargerId("dup");
        Pushed first = push(charger, List.of(sample(at(9, 0), 1, 500L)), 0);
        Pushed replay = push(charger, List.of(), 1);

        assertThat(store.latestRevision(charger)).hasValueSatisfying(r ->
                assertThat(r.recordedAt()).isEqualTo(first.recordedAt()));
        assertThat(registry.find(charger)).hasValueSatisfying(info ->
                assertThat(info.lastPushAt()).isEqualTo(replay.recordedAt()));
        assertThat(store.recentBatches(charger, 5)).extracting(IngestBatch::batchId)
                .containsExactly(replay.batchId(), first.batchId());
    }

    // ---------------------------------------------------------------- stored content and read paths

    @Test
    void roundTripsEveryStoredFieldIncludingFlagsAndPrecision() {
        String charger = MysqlContainerSupport.newChargerId("rt");
        Sample sample = new Sample(at(12, 0).plusMillis(123), at(12, 0), 7, null, new BigDecimal("999.99"));
        Set<QualityFlag> flags = Set.of(QualityFlag.CLOCK_DRIFT, QualityFlag.MISSING_ENERGY);
        store.inChargerTransaction(charger, tx -> {
            long batchId = tx.insertBatch(new IngestCounts(1, 1, 0, 0, 1));
            tx.insertRevisions(List.of(new Revision(charger, batchId, tx.snapshot().recordedAt(), null, flags,
                    sample)));
            return null;
        });

        Reading belief = store.belief(charger, at(12, 0), Instant.now().plusSeconds(3600)).orElseThrow();
        assertThat(belief.energyWh()).isNull();
        assertThat(belief.temperatureC()).isEqualByComparingTo("999.99");
        assertThat(belief.temperatureC().scale()).isEqualTo(2);
        assertThat(belief.ratedPowerW()).isNull();
        assertThat(belief.flags()).isEqualTo(flags);

        Revision stored = store.recentRevisions(charger, at(12, 0), 1).get(0);
        assertThat(stored.sample().reportedAt()).isEqualTo(at(12, 0).plusMillis(123));
        assertThat(stored.sample().sequence()).isEqualTo(7L);
        assertThat(stored.flags()).isEqualTo(flags);
    }

    @Test
    void historyLimitTakesTheMostRecentRevisionsOldestFirst() {
        String charger = MysqlContainerSupport.newChargerId("hist");
        for (int seq = 1; seq <= 5; seq++) {
            push(charger, List.of(sample(at(10, 0), seq, 1000L + seq)), 0);
        }
        assertThat(store.recentRevisions(charger, at(10, 0), 3))
                .extracting(r -> r.sample().sequence()).containsExactly(3L, 4L, 5L);
        assertThat(store.recentRevisions(charger, at(10, 0), 50)).hasSize(5);
        assertThat(store.countRevisions(charger, at(10, 0))).isEqualTo(5);
        assertThatThrownBy(() -> store.recentRevisions(charger, at(10, 0), 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void batchLimitTakesTheMostRecentBatches() {
        String charger = MysqlContainerSupport.newChargerId("blim");
        List<Pushed> pushes = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            pushes.add(push(charger, List.of(sample(at(8, 5 * i), i + 1, 10L * i)), 0));
        }
        assertThat(store.recentBatches(charger, 2)).extracting(IngestBatch::batchId)
                .containsExactly(pushes.get(3).batchId(), pushes.get(2).batchId());
        assertThat(store.recentBatches("unknown-" + charger, 5)).isEmpty();
    }

    @Test
    void beliefSeriesReturnsOneReadingPerIntervalIncludingEmptyEnergy() {
        String charger = MysqlContainerSupport.newChargerId("series");
        push(charger, List.of(sample(at(6, 0), 1, 10L), sample(at(6, 10), 2, null, "21.00")), 0);
        push(charger, List.of(sample(at(6, 10), 3, 30L)), 0);

        List<Reading> series = store.beliefSeries(charger, at(6, 0), at(6, 15), Instant.now().plusSeconds(60));
        assertThat(series).extracting(Reading::intervalStart).containsExactly(at(6, 0), at(6, 10));
        assertThat(series.get(1).energyWh()).isEqualTo(30L);
        // Boundaries are inclusive; an empty range or unknown charger gives an empty series.
        assertThat(store.beliefSeries(charger, at(6, 10), at(6, 10), Instant.now().plusSeconds(60)))
                .extracting(Reading::sourceSequence).containsExactly(3L);
        assertThat(store.beliefSeries("unknown-" + charger, at(6, 0), at(6, 15), Instant.now())).isEmpty();
    }

    @Test
    void latestRevisionFollowsRecordedAtThenIntervalThenSequence() {
        String charger = MysqlContainerSupport.newChargerId("latest");
        assertThat(store.latestRevision(charger)).isEmpty();
        push(charger, List.of(sample(at(5, 20), 1, 1L), sample(at(5, 25), 2, 2L)), 0);
        Pushed second = push(charger, List.of(sample(at(5, 0), 3, 3L)), 0);

        assertThat(store.latestRevision(charger)).hasValueSatisfying(r -> {
            assertThat(r.recordedAt()).isEqualTo(second.recordedAt());
            assertThat(r.intervalStart()).isEqualTo(at(5, 0));
        });
    }

    @Test
    void nearestWithEnergySkipsIntervalsWithoutEnergyAcrossPages() {
        String charger = MysqlContainerSupport.newChargerId("near");
        // Energy at 00:00, then 40 temperature-only intervals (more than one search page), then energy at 03:25.
        List<Sample> samples = new ArrayList<>();
        samples.add(sample(at(0, 0), 1, 1_000L));
        for (int i = 1; i <= 40; i++) {
            samples.add(new Sample(at(0, 0).plus(Duration.ofMinutes(5L * i)).plusSeconds(1),
                    at(0, 0).plus(Duration.ofMinutes(5L * i)), 1 + i, null, new BigDecimal("20.00")));
        }
        samples.add(sample(at(3, 25), 100, 2_000L));
        push(charger, samples, 0);

        // Core runs these searches inside the transaction; the nearest energy from 03:25 is 40 intervals back.
        store.inChargerTransaction(charger, tx -> {
            assertThat(tx.nearestEarlierWithEnergy(at(3, 25))).hasValueSatisfying(r ->
                    assertThat(r.intervalStart()).isEqualTo(at(0, 0)));
            assertThat(tx.nearestEarlierWithEnergy(at(0, 0))).isEmpty();
            assertThat(tx.nearestLaterWithEnergy(at(0, 0))).hasValueSatisfying(r ->
                    assertThat(r.intervalStart()).isEqualTo(at(3, 25)));
            assertThat(tx.nearestLaterWithEnergy(at(3, 25))).isEmpty();
            return null;
        });
    }

    @Test
    void nearestWithEnergyPagesPastAnIntervalWithMoreRevisionsThanAPage() {
        String charger = MysqlContainerSupport.newChargerId("nrev");
        // Energy at 00:00 and 02:45. Between them, without energy in the belief: 00:05 and 02:40 with 40 revisions
        // each (older ones carry energy, the belief does not), and 30 single-revision intervals 00:10..02:35.
        // The search pages are 4, then 32 index entries, so in both directions a 32-entry page holds the 30 single
        // intervals and is cut inside the next 40-revision interval, which must still be judged by its belief.
        List<Sample> samples = new ArrayList<>();
        long[] seq = {0};
        samples.add(sample(at(0, 0), ++seq[0], 1_000L));
        addRevisionsWithoutEnergyInBelief(samples, at(0, 5), seq);
        for (int i = 0; i < 30; i++) {
            samples.add(sample(at(0, 10).plus(Duration.ofMinutes(5L * i)), ++seq[0], null, "20.00"));
        }
        addRevisionsWithoutEnergyInBelief(samples, at(2, 40), seq);
        samples.add(sample(at(2, 45), ++seq[0], 2_000L));
        push(charger, samples, 0);

        store.inChargerTransaction(charger, tx -> {
            assertThat(tx.nearestEarlierWithEnergy(at(2, 45))).hasValueSatisfying(r ->
                    assertThat(r.intervalStart()).isEqualTo(at(0, 0)));
            assertThat(tx.nearestLaterWithEnergy(at(0, 0))).hasValueSatisfying(r ->
                    assertThat(r.intervalStart()).isEqualTo(at(2, 45)));
            return null;
        });
    }

    /** 40 revisions of one interval: 39 with energy, then the belief (highest sequence) without. */
    private static void addRevisionsWithoutEnergyInBelief(List<Sample> samples, Instant interval, long[] seq) {
        for (int i = 0; i < 39; i++) {
            samples.add(sample(interval, ++seq[0], 1_500L));
        }
        samples.add(sample(interval, ++seq[0], null, "20.00"));
    }

    // ---------------------------------------------------------------- transaction behaviour

    @Test
    void recordedAtIsMonotonicPerChargerEvenForBackToBackPushes() {
        String charger = MysqlContainerSupport.newChargerId("mono");
        Instant previous = null;
        for (int seq = 1; seq <= 20; seq++) {
            Pushed pushed = push(charger, List.of(sample(at(4, 0), seq, seq * 10L)), 0);
            if (previous != null) {
                assertThat(pushed.recordedAt()).isAfter(previous);
            }
            previous = pushed.recordedAt();
        }
    }

    @Test
    void recordedAtStaysAfterLastPushWhenTheDatabaseClockStepsBack() throws SQLException {
        String charger = MysqlContainerSupport.newChargerId("clamp");
        Pushed first = push(charger, List.of(sample(at(4, 0), 1, 10L)), 0);
        // Simulate a clock step back: last_push_at lies an hour ahead of the database clock (ADR 0006 clamp).
        try (Connection other = dataSource.getConnection();
                PreparedStatement skew = other.prepareStatement(
                        "UPDATE charger SET last_push_at = UTC_TIMESTAMP(6) + INTERVAL 1 HOUR WHERE id = ?")) {
            skew.setString(1, charger);
            assertThat(skew.executeUpdate()).isEqualTo(1);
        }
        Instant skewedLastPush = registry.find(charger).orElseThrow().lastPushAt();
        assertThat(skewedLastPush).isAfter(first.recordedAt().plus(Duration.ofMinutes(59)));

        Pushed second = push(charger, List.of(sample(at(4, 5), 2, 20L)), 0);

        assertThat(second.recordedAt()).isEqualTo(skewedLastPush.plusNanos(1_000));
        assertThat(store.recentBatches(charger, 1)).extracting(IngestBatch::receivedAt)
                .containsExactly(second.recordedAt());
        assertThat(store.latestRevision(charger)).hasValueSatisfying(r -> {
            assertThat(r.recordedAt()).isEqualTo(second.recordedAt());
            assertThat(r.sample().sequence()).isEqualTo(2L);
        });
        Instant now = Instant.now().plus(Duration.ofDays(2));
        assertThat(store.belief(charger, at(4, 5), now)).hasValueSatisfying(r ->
                assertThat(r.recordedAt()).isEqualTo(second.recordedAt()));
        assertThat(store.belief(charger, at(4, 5), second.recordedAt().minusNanos(1_000))).isEmpty();
        assertThat(registry.find(charger)).hasValueSatisfying(info ->
                assertThat(info.lastPushAt()).isEqualTo(second.recordedAt()));
    }

    @Test
    void asOfWithSubMicrosecondDigitsIsFloored() {
        String charger = MysqlContainerSupport.newChargerId("floor");
        Pushed pushed = push(charger, List.of(sample(at(6, 0), 1, 5L)), 0);
        // 400 ns before the recording time floors to one microsecond before it: not yet believed.
        Instant justBefore = pushed.recordedAt().minusNanos(400);
        assertThat(store.belief(charger, at(6, 0), justBefore)).isEmpty();
        // 400 ns after the recording time floors to the recording time itself: believed.
        assertThat(store.belief(charger, at(6, 0), pushed.recordedAt().plusNanos(400))).hasValueSatisfying(r ->
                assertThat(r.recordedAt()).isEqualTo(pushed.recordedAt()));
    }

    @Test
    void unitOfWorkRunsAtReadCommittedWithAutoCommitOff() throws SQLException {
        String charger = MysqlContainerSupport.newChargerId("iso");
        try (Connection real = dataSource.getConnection()) {
            JdbcSampleStore onOneConnection = new JdbcSampleStore();
            MysqlContainerSupport.injectDataSource(onOneConnection,
                    FaultInjectingDataSource.sharingOneConnection(real));
            onOneConnection.inChargerTransaction(charger, tx -> {
                try (Statement statement = real.createStatement();
                        ResultSet rs = statement.executeQuery(
                                "SELECT @@SESSION.transaction_isolation, @@SESSION.autocommit")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getString(1)).isEqualTo("READ-COMMITTED");
                    assertThat(rs.getInt(2)).isZero();
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
                return null;
            });
        }
    }

    /**
     * The runtime pool uses {@code useLocalSessionState=true} and a READ COMMITTED default (telemetry-config.json):
     * the driver then skips statements it believes are no-ops. The server, not the driver's local copy, must still
     * see READ COMMITTED with autocommit off inside the unit of work, and autocommit back on afterwards; whether the
     * connection starts at the pool default or at the server default.
     */
    @Test
    void unitOfWorkIsolationHoldsOnTheServerWithLocalSessionState() throws SQLException {
        for (int startIsolation : new int[] {Connection.TRANSACTION_READ_COMMITTED,
                Connection.TRANSACTION_REPEATABLE_READ}) {
            String charger = MysqlContainerSupport.newChargerId("lss");
            try (Connection real = MysqlContainerSupport
                    .dataSource("rewriteBatchedStatements=true&useLocalSessionState=true").getConnection()) {
                real.setTransactionIsolation(startIsolation);
                JdbcSampleStore onOneConnection = new JdbcSampleStore();
                MysqlContainerSupport.injectDataSource(onOneConnection,
                        FaultInjectingDataSource.sharingOneConnection(real));
                onOneConnection.inChargerTransaction(charger, tx -> {
                    assertThat(serverSession(real)).isEqualTo("READ-COMMITTED/0");
                    return null;
                });
                String expectedAfter = (startIsolation == Connection.TRANSACTION_READ_COMMITTED
                        ? "READ-COMMITTED" : "REPEATABLE-READ") + "/1";
                assertThat(serverSession(real)).isEqualTo(expectedAfter);
            }
        }
    }

    private static String serverSession(Connection connection) {
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(
                        "SELECT @@SESSION.transaction_isolation, @@SESSION.autocommit")) {
            assertThat(rs.next()).isTrue();
            return rs.getString(1) + "/" + rs.getInt(2);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void recordedAtComesFromTheDatabaseClockWithMicrosecondsAndTheCorrectInstant() {
        String charger = MysqlContainerSupport.newChargerId("clock");
        Pushed pushed = push(charger, List.of(sample(at(2, 0), 1, 1L)), 0);

        // Non-UTC JVM zone: a conversion mistake would shift this by 5h30m.
        assertThat(Duration.between(pushed.recordedAt(), Instant.now()).abs()).isLessThan(Duration.ofMinutes(2));
        assertThat(pushed.recordedAt().getNano() % 1000).isZero();
    }

    @Test
    void timeZoneOfTheConnectionDoesNotChangeStoredInstants() {
        String charger = MysqlContainerSupport.newChargerId("tz");
        Pushed pushed = push(charger, List.of(sample(at(18, 30), 1, 77L)), 0);

        // Same JVM zone (Asia/Kolkata), but a session pinned to Los Angeles, plus a UTC pin for the same data.
        for (String params : new String[] {
                "connectionTimeZone=America/Los_Angeles&forceConnectionTimeZoneToSession=true",
                "connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"}) {
            JdbcSampleStore other = new JdbcSampleStore();
            MysqlContainerSupport.injectDataSource(other, MysqlContainerSupport.dataSource(params));
            assertThat(other.belief(charger, at(18, 30), Instant.now().plusSeconds(60))).hasValueSatisfying(r -> {
                assertThat(r.intervalStart()).isEqualTo(at(18, 30));
                assertThat(r.recordedAt()).isEqualTo(pushed.recordedAt());
            });
            assertThat(other.recentBatches(charger, 1)).extracting(IngestBatch::receivedAt)
                    .containsExactly(pushed.recordedAt());
        }
    }

    @Test
    void snapshotOnFirstPushHasNoOptionalFieldsAndLaterPushesSeeRatingAndFirmware() {
        String charger = MysqlContainerSupport.newChargerId("snap");
        ChargerSnapshot first = store.inChargerTransaction(charger, tx -> {
            ChargerSnapshot snapshot = tx.snapshot();
            tx.insertBatch(new IngestCounts(0, 0, 0, 0, 0));
            tx.updateCharger(new ChargerUpdate(RATED_W, null, "fw-2.1", 42L, at(1, 0)));
            return snapshot;
        });
        assertThat(first.chargerId()).isEqualTo(charger);
        assertThat(first.registeredRatedPowerW()).isNull();
        assertThat(first.lastPushAt()).isNull();
        assertThat(first.maxSourceSeq()).isNull();

        ChargerSnapshot second = store.inChargerTransaction(charger, ChargerTransaction::snapshot);
        assertThat(second.registeredRatedPowerW()).isEqualTo(RATED_W);
        assertThat(second.firmwareVersion()).isEqualTo("fw-2.1");
        assertThat(second.maxSourceSeq()).isEqualTo(42L);
        assertThat(second.maxSeqInterval()).isEqualTo(at(1, 0));
        assertThat(second.recordedAt()).isAfter(first.recordedAt());
        assertThat(registry.find(charger)).hasValueSatisfying(info -> {
            assertThat(info.ratedPowerW()).isEqualTo(RATED_W);
            assertThat(info.firmwareVersion()).isEqualTo("fw-2.1");
        });
    }

    @Test
    void exceptionInsideWorkRollsBackEverythingIncludingRegistration() {
        String charger = MysqlContainerSupport.newChargerId("rollback");
        assertThatThrownBy(() -> store.inChargerTransaction(charger, tx -> {
            long batchId = tx.insertBatch(new IngestCounts(1, 1, 0, 0, 0));
            tx.insertRevisions(List.of(new Revision(charger, batchId, tx.snapshot().recordedAt(), null, Set.of(),
                    sample(at(7, 0), 1, 1L))));
            tx.updateCharger(new ChargerUpdate(RATED_W, null, null, 1L, at(7, 0)));
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class).hasMessage("boom");

        assertThat(registry.find(charger)).isEmpty();
        assertThat(store.countRevisions(charger, at(7, 0))).isZero();
        assertThat(store.recentBatches(charger, 5)).isEmpty();
    }

    @Test
    void failedPushKeepsLastPushAtOfPreviousBatch() {
        String charger = MysqlContainerSupport.newChargerId("keep");
        Pushed good = push(charger, List.of(sample(at(7, 30), 1, 1L)), 0);
        assertThatThrownBy(() -> store.inChargerTransaction(charger, tx -> {
            tx.insertBatch(new IngestCounts(1, 1, 0, 0, 0));
            throw new IllegalArgumentException("nope");
        })).isInstanceOf(IllegalArgumentException.class);
        assertThat(registry.find(charger)).hasValueSatisfying(info ->
                assertThat(info.lastPushAt()).isEqualTo(good.recordedAt()));
    }

    @Test
    void transactionRestoresAutoCommitAndIsolationOnTheSameConnection() throws SQLException {
        String charger = MysqlContainerSupport.newChargerId("restore");
        try (Connection real = dataSource.getConnection()) {
            JdbcSampleStore onOneConnection = new JdbcSampleStore();
            MysqlContainerSupport.injectDataSource(onOneConnection,
                    FaultInjectingDataSource.sharingOneConnection(real));
            boolean autoCommitBefore = real.getAutoCommit();
            int isolationBefore = real.getTransactionIsolation();

            onOneConnection.inChargerTransaction(charger, tx -> null);
            assertThat(real.getAutoCommit()).isEqualTo(autoCommitBefore);
            assertThat(real.getTransactionIsolation()).isEqualTo(isolationBefore);

            assertThatThrownBy(() -> onOneConnection.inChargerTransaction(charger, tx -> {
                throw new IllegalStateException("fail");
            })).isInstanceOf(IllegalStateException.class);
            assertThat(real.getAutoCommit()).isEqualTo(autoCommitBefore);
            assertThat(real.getTransactionIsolation()).isEqualTo(isolationBefore);
        }
    }

    @Test
    void uniqueIdentityKeyRejectsSecondRevisionOfSameEmission() throws SQLException {
        String charger = MysqlContainerSupport.newChargerId("uk");
        push(charger, List.of(sample(at(11, 0), 9, 1L)), 0);
        // The classifier must prevent this; if it ever does not, the database is the safety net (ADR 0002).
        assertThatThrownBy(() -> store.inChargerTransaction(charger, tx -> {
            long batchId = tx.insertBatch(new IngestCounts(1, 1, 0, 0, 0));
            tx.insertRevisions(List.of(new Revision(charger, batchId, tx.snapshot().recordedAt(), null, Set.of(),
                    sample(at(11, 0), 9, 2L))));
            return null;
        })).isInstanceOf(StoreException.class);
        assertThat(store.countRevisions(charger, at(11, 0))).isEqualTo(1);
        assertThat(store.recentBatches(charger, 5)).hasSize(1);

        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO sample_revision (charger_id, interval_start, source_seq, energy_wh, reported_at,"
                             + " recorded_at, batch_id) VALUES (?, ?, 9, 5, NOW(3), UTC_TIMESTAMP(6), 1)")) {
            statement.setString(1, charger);
            statement.setObject(2, java.time.LocalDateTime.ofInstant(at(11, 0), java.time.ZoneOffset.UTC));
            assertThatThrownBy(statement::executeUpdate).isInstanceOf(SQLException.class)
                    .satisfies(e -> assertThat(((SQLException) e).getErrorCode()).isEqualTo(1062));
        }
    }

    @Test
    void sameChargerPushesSerialiseOnTheRowLock() throws Exception {
        String charger = MysqlContainerSupport.newChargerId("serial");
        CountDownLatch firstInside = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Pushed> first = pool.submit(() -> store.inChargerTransaction(charger, tx -> {
                long batchId = tx.insertBatch(new IngestCounts(1, 1, 0, 0, 0));
                tx.insertRevisions(List.of(new Revision(charger, batchId, tx.snapshot().recordedAt(), null, Set.of(),
                        sample(at(13, 0), 1, 1L))));
                tx.updateCharger(new ChargerUpdate(null, null, null, 1L, at(13, 0)));
                firstInside.countDown();
                awaitQuietly(releaseFirst);
                return new Pushed(batchId, tx.snapshot().recordedAt());
            }));
            assertThat(firstInside.await(20, TimeUnit.SECONDS)).isTrue();

            Future<ChargerSnapshot> second = pool.submit(() -> store.inChargerTransaction(charger, tx -> tx.snapshot()));
            Thread.sleep(700);
            assertThat(second.isDone()).as("second push must wait for the charger lock").isFalse();

            releaseFirst.countDown();
            Pushed firstPushed = first.get(20, TimeUnit.SECONDS);
            ChargerSnapshot secondSnapshot = second.get(20, TimeUnit.SECONDS);
            // The second transaction saw the first one's commit and was stamped after it.
            assertThat(secondSnapshot.lastPushAt()).isEqualTo(firstPushed.recordedAt());
            assertThat(secondSnapshot.recordedAt()).isAfter(firstPushed.recordedAt());
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void lockWaitTimeoutIsUnavailableWithRetryAfterAndNoRetry() throws Exception {
        String charger = MysqlContainerSupport.newChargerId("lockwait");
        JdbcSampleStore impatient = new JdbcSampleStore();
        // Session lock wait of 1 s, as the compose stack sets it for all pooled connections (ADR 0010).
        MysqlContainerSupport.injectDataSource(impatient,
                MysqlContainerSupport.dataSource("rewriteBatchedStatements=true&sessionVariables=innodb_lock_wait_timeout=1"));

        CountDownLatch holderInside = new CountDownLatch(1);
        CountDownLatch releaseHolder = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> holder = pool.submit(() -> store.inChargerTransaction(charger, tx -> {
                holderInside.countDown();
                awaitQuietly(releaseHolder);
                return null;
            }));
            assertThat(holderInside.await(20, TimeUnit.SECONDS)).isTrue();

            AtomicInteger workRuns = new AtomicInteger();
            long started = System.nanoTime();
            assertThatThrownBy(() -> impatient.inChargerTransaction(charger, tx -> {
                workRuns.incrementAndGet();
                return null;
            })).isInstanceOf(TelemetryUnavailableException.class)
                    .satisfies(e -> assertThat(((TelemetryUnavailableException) e).getRetryAfter())
                            .isEqualTo(Duration.ofSeconds(5)));
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

            assertThat(workRuns.get()).as("lock timeout must not re-run the unit of work").isZero();
            assertThat(elapsedMillis).isLessThan(5_000L);
            releaseHolder.countDown();
            holder.get(20, TimeUnit.SECONDS);
        } finally {
            releaseHolder.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void deadlockIsRetriedAsAWholeUnitOfWork() {
        String charger = MysqlContainerSupport.newChargerId("deadlock");
        DataSource flaky = FaultInjectingDataSource.failing(dataSource, "INSERT INTO sample_revision", 1, 1213, "40001");
        JdbcSampleStore retrying = new JdbcSampleStore();
        MysqlContainerSupport.injectDataSource(retrying, flaky);

        List<Instant> recordedPerAttempt = new ArrayList<>();
        Pushed result = retrying.inChargerTransaction(charger, tx -> {
            recordedPerAttempt.add(tx.snapshot().recordedAt());
            long batchId = tx.insertBatch(new IngestCounts(1, 1, 0, 0, 0));
            tx.insertRevisions(List.of(new Revision(charger, batchId, tx.snapshot().recordedAt(), null, Set.of(),
                    sample(at(14, 0), 1, 1L))));
            tx.updateCharger(new ChargerUpdate(null, null, null, 1L, at(14, 0)));
            return new Pushed(batchId, tx.snapshot().recordedAt());
        });

        assertThat(recordedPerAttempt).hasSize(2);
        assertThat(result.recordedAt()).isEqualTo(recordedPerAttempt.get(1));
        // The first attempt's batch row was rolled back; only the second attempt's batch is visible.
        assertThat(store.recentBatches(charger, 5)).extracting(IngestBatch::batchId).containsExactly(result.batchId());
        assertThat(store.countRevisions(charger, at(14, 0))).isEqualTo(1);
    }

    @Test
    void deadlockAfterThreeAttemptsIsUnavailableAndPersistsNothing() {
        String charger = MysqlContainerSupport.newChargerId("deadlock3");
        DataSource alwaysFlaky = FaultInjectingDataSource.failing(dataSource, "INSERT INTO sample_revision", 10,
                1213, "40001");
        JdbcSampleStore retrying = new JdbcSampleStore();
        MysqlContainerSupport.injectDataSource(retrying, alwaysFlaky);

        AtomicInteger attempts = new AtomicInteger();
        assertThatThrownBy(() -> retrying.inChargerTransaction(charger, tx -> {
            attempts.incrementAndGet();
            long batchId = tx.insertBatch(new IngestCounts(1, 1, 0, 0, 0));
            tx.insertRevisions(List.of(new Revision(charger, batchId, tx.snapshot().recordedAt(), null, Set.of(),
                    sample(at(14, 30), 1, 1L))));
            return null;
        })).isInstanceOf(TelemetryUnavailableException.class);

        assertThat(attempts.get()).isEqualTo(3);
        assertThat(store.recentBatches(charger, 5)).isEmpty();
    }

    @Test
    void unreachableDatabaseIsUnavailableNotAnUnexpectedError() {
        JdbcSampleStore offline = new JdbcSampleStore();
        MysqlContainerSupport.injectDataSource(offline, closedPortDataSource());
        assertThatThrownBy(() -> offline.inChargerTransaction("offline-1", tx -> null))
                .isInstanceOf(TelemetryUnavailableException.class);
        assertThatThrownBy(() -> offline.latestRevision("offline-1"))
                .isInstanceOf(TelemetryUnavailableException.class);
    }

    // ---------------------------------------------------------------- helpers

    private static DataSource closedPortDataSource() {
        com.mysql.cj.jdbc.MysqlDataSource ds = new com.mysql.cj.jdbc.MysqlDataSource();
        ds.setURL("jdbc:mysql://127.0.0.1:1/telemetry?connectTimeout=2000");
        ds.setUser("nobody");
        ds.setPassword("nobody");
        return ds;
    }

    private record Pushed(long batchId, Instant recordedAt) {
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Commits one push with {@code created} new revisions and {@code duplicates} replayed samples. */
    private static Pushed push(String chargerId, List<Sample> created, int duplicates) {
        int total = created.size() + duplicates;
        IngestCounts counts = new IngestCounts(total, created.size(), duplicates, 0, 0);
        return store.inChargerTransaction(chargerId, tx -> {
            Instant recordedAt = tx.snapshot().recordedAt();
            long batchId = tx.insertBatch(counts);
            List<Revision> revisions = new ArrayList<>();
            for (Sample sample : created) {
                revisions.add(new Revision(chargerId, batchId, recordedAt, RATED_W, Set.of(), sample));
            }
            tx.insertRevisions(revisions);
            tx.updateCharger(new ChargerUpdate(RATED_W, null, null, null, null));
            return new Pushed(batchId, recordedAt);
        });
    }

    private static Instant at(int hour, int minute) {
        return DAY.plus(Duration.ofHours(hour).plusMinutes(minute));
    }

    private static Sample sample(Instant interval, long sequence, Long energyWh) {
        return sample(interval, sequence, energyWh, null);
    }

    private static Sample sample(Instant interval, long sequence, Long energyWh, String temperature) {
        return new Sample(interval.plusSeconds(3), interval, sequence, energyWh,
                temperature == null ? null : new BigDecimal(temperature));
    }
}
