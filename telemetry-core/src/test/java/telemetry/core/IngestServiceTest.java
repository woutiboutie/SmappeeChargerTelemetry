package telemetry.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static telemetry.core.Fixture.at;
import static telemetry.core.Fixture.DAY1;
import static telemetry.core.Fixture.DAY2;
import static telemetry.core.Fixture.sample;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import telemetry.api.BatchTooLargeException;
import telemetry.api.ChargerInfo;
import telemetry.api.IngestBatch;
import telemetry.api.IngestCounts;
import telemetry.api.IngestRequest;
import telemetry.api.IngestResult;
import telemetry.api.InvalidRequestException;
import telemetry.api.InvalidSamplesException;
import telemetry.api.QualityFlag;
import telemetry.api.Revision;
import telemetry.api.SampleError;
import telemetry.api.SampleOutcome;
import telemetry.api.SampleResult;
import telemetry.api.ValidationCode;

class IngestServiceTest {

    private static final String CHARGER = "charger-001";

    private Fixture fx;

    @BeforeEach
    void setUp() {
        fx = new Fixture();
    }

    private static List<SampleOutcome> outcomes(IngestResult result) {
        return result.samples().stream().map(SampleResult::outcome).toList();
    }

    private static Map<String, Object> temp(Map<String, Object> sample, Object value) {
        sample.put("temperatureC", value);
        return sample;
    }

    /** The first batch of the worked example: three intervals on day 1 (architecture section 4). */
    private IngestResult firstPush() {
        fx.at(at(DAY1, "15:10:04"));
        return fx.push(CHARGER, 22_000,
                sample(at(DAY1, "15:00:03"), 1001, 100_000),
                sample(at(DAY1, "15:05:02"), 1002, 101_200),
                sample(at(DAY1, "15:10:04"), 1003, 102_900));
    }

    @Test
    void workedExampleReplayCorrectionAndAsOfAnswers() {
        IngestResult first = firstPush();
        assertThat(outcomes(first)).containsOnly(SampleOutcome.CREATED);
        assertThat(first.summary()).isEqualTo(new IngestCounts(3, 3, 0, 0, 0));

        // 19:15 replay: the three delivered intervals again, plus 48 buffered intervals and the current one
        fx.at(at(DAY1, "19:15:20"));
        List<Map<String, Object>> replay = new ArrayList<>();
        replay.add(sample(at(DAY1, "15:00:03"), 1001, 100_000));
        replay.add(sample(at(DAY1, "15:05:02"), 1002, 101_200));
        replay.add(sample(at(DAY1, "15:10:04"), 1003, 102_900));
        for (int k = 1; k <= 49; k++) {
            Instant interval = Instant.parse(at(DAY1, "15:15:02")).plusSeconds(300L * (k - 1));
            replay.add(sample(interval.toString(), 1003 + k, 102_900L + 1_000L * k));
        }
        IngestResult second = fx.push(CHARGER, 22_000, replay.toArray(new Map[0]));
        assertThat(second.summary()).isEqualTo(new IngestCounts(52, 49, 3, 0, 0));
        assertThat(outcomes(second).subList(0, 3)).containsOnly(SampleOutcome.DUPLICATE);
        assertThat(outcomes(second).subList(3, 52)).containsOnly(SampleOutcome.CREATED);

        // day 2 09:00: 15:05 is corrected with a higher sequence
        fx.at(at(DAY2, "09:00:11"));
        IngestResult correction = fx.push(CHARGER, 22_000, sample(at(DAY1, "15:05:02"), 1218, 101_650));
        assertThat(outcomes(correction)).containsExactly(SampleOutcome.CREATED);

        List<IngestBatch> batches = fx.store.allBatches(CHARGER);
        assertThat(batches).hasSize(3);
        assertThat(batches.get(1).counts()).isEqualTo(new IngestCounts(52, 49, 3, 0, 0));

        // belief: today 101 650, as of day 1 at 23:59 it was 101 200
        assertThat(fx.queries().reading(CHARGER, Instant.parse(at(DAY1, "15:05:00")), null).reading().energyWh())
                .isEqualTo(101_650L);
        assertThat(fx.queries().reading(CHARGER, Instant.parse(at(DAY1, "15:05:00")),
                Instant.parse(at(DAY1, "23:59:00"))).reading().energyWh()).isEqualTo(101_200L);
        assertThat(fx.queries().history(CHARGER, Instant.parse(at(DAY1, "15:05:00")), 100).items())
                .extracting(r -> r.sample().sequence()).containsExactly(1002L, 1218L);
        assertThat(fx.queries().history(CHARGER, Instant.parse(at(DAY1, "15:05:00")), 100).truncated()).isFalse();
    }

    @Test
    void energyIs2900WhTodayAndAsOfDayOne() {
        firstPush();
        fx.at(at(DAY1, "19:15:20"));
        fx.push(CHARGER, 22_000, sample(at(DAY1, "19:15:02"), 1052, 151_900));
        fx.at(at(DAY2, "09:00:11"));
        fx.push(CHARGER, 22_000, sample(at(DAY1, "15:05:02"), 1218, 101_650));

        var today = fx.energy().energy(CHARGER, Instant.parse(at(DAY1, "15:00:00")),
                Instant.parse(at(DAY1, "15:10:00")), null);
        var asOfDayOne = fx.energy().energy(CHARGER, Instant.parse(at(DAY1, "15:00:00")),
                Instant.parse(at(DAY1, "15:10:00")), Instant.parse(at(DAY1, "23:59:00")));

        assertThat(today.energyWh()).isEqualTo(2_900L);
        assertThat(asOfDayOne.energyWh()).isEqualTo(2_900L);
        assertThat(today.complete()).isTrue();
        assertThat(today.coverage().expectedReadings()).isEqualTo(3);
        assertThat(today.coverage().missingReadings()).isZero();
    }

    @Test
    void latestReadingFollowsTheMostRecentStoringPush() {
        firstPush();
        fx.at(at(DAY1, "19:15:20"));
        fx.push(CHARGER, 22_000, sample(at(DAY1, "15:00:03"), 1001, 100_000));  // duplicate only
        fx.at(at(DAY2, "09:00:11"));
        fx.push(CHARGER, 22_000, sample(at(DAY1, "15:05:02"), 1218, 101_650));

        var latest = fx.queries().latest(CHARGER);
        assertThat(latest.reading().intervalStart()).isEqualTo(Instant.parse(at(DAY1, "15:05:00")));
        assertThat(latest.reading().energyWh()).isEqualTo(101_650L);
        assertThat(latest.revisionCount()).isEqualTo(2);
        assertThat(latest.lastPushAt()).isEqualTo(Instant.parse(at(DAY2, "09:00:11")));
    }

    @Test
    void duplicateOnlyPushMovesLastPushButNotLatestReading() {
        firstPush();
        fx.at(at(DAY1, "19:15:20"));
        fx.push(CHARGER, 22_000, sample(at(DAY1, "15:00:03"), 1001, 100_000));

        var latest = fx.queries().latest(CHARGER);
        assertThat(latest.reading().intervalStart()).isEqualTo(Instant.parse(at(DAY1, "15:10:00")));
        assertThat(latest.lastPushAt()).isEqualTo(Instant.parse(at(DAY1, "19:15:20")));
    }

    @Test
    void inBatchRepeatIsCreatedThenDuplicateAndNotAUniqueKeyFailure() {
        fx.at(at(DAY1, "15:10:04"));
        IngestResult result = fx.push(CHARGER, 22_000,
                sample(at(DAY1, "15:00:03"), 1001, 100_000),
                sample(at(DAY1, "15:00:03"), 1001, 100_000));
        assertThat(outcomes(result)).containsExactly(SampleOutcome.CREATED, SampleOutcome.DUPLICATE);
        assertThat(result.summary()).isEqualTo(new IngestCounts(2, 1, 1, 0, 0));
        assertThat(fx.store.allRevisions(CHARGER)).hasSize(1);
    }

    @Test
    void inBatchSameKeyDifferentContentIsConflictAndFirstWriteWins() {
        fx.at(at(DAY1, "15:10:04"));
        IngestResult result = fx.push(CHARGER, 22_000,
                sample(at(DAY1, "15:00:03"), 1001, 100_000),
                sample(at(DAY1, "15:00:03"), 1001, 100_500));
        assertThat(outcomes(result)).containsExactly(SampleOutcome.CREATED, SampleOutcome.CONFLICT);
        assertThat(fx.store.allRevisions(CHARGER)).singleElement()
                .satisfies(r -> assertThat(r.sample().energyWh()).isEqualTo(100_000L));
    }

    @Test
    void storedKeyWithDifferentContentIsConflictAndNothingIsOverwritten() {
        firstPush();
        fx.at(at(DAY1, "19:15:20"));
        IngestResult result = fx.push(CHARGER, 22_000, sample(at(DAY1, "15:05:02"), 1002, 999_999));
        assertThat(outcomes(result)).containsExactly(SampleOutcome.CONFLICT);
        assertThat(result.summary()).isEqualTo(new IngestCounts(1, 0, 0, 1, 0));
        assertThat(fx.store.allRevisions(CHARGER)).hasSize(3);
    }

    @Test
    void replayComparesAfterNormalisingToStoragePrecision() {
        fx.at(at(DAY1, "15:10:04"));
        fx.push(CHARGER, 22_000, sample(at(DAY1, "15:00:03"), 1001, 100_000, 31.46));
        fx.at(at(DAY1, "19:15:20"));
        IngestResult replay = fx.push(CHARGER, 22_000,
                sample(at(DAY1, "15:00:03"), 1001, 100_000, new BigDecimal("31.456")));
        assertThat(outcomes(replay)).containsExactly(SampleOutcome.DUPLICATE);
    }

    @Test
    void sameSequenceOnADifferentIntervalIsANewEmission() {
        firstPush();
        IngestResult result = fx.push(CHARGER, 22_000, sample(at(DAY1, "15:15:02"), 1002, 103_000));
        assertThat(outcomes(result)).containsExactly(SampleOutcome.CREATED);
    }

    @Test
    void batchOverMaxSizeIsRejectedBeforeAnythingIsStored() {
        var settings = new ValidationSettings(java.time.Duration.ofMinutes(5), java.time.Duration.ofDays(90),
                java.time.Duration.ofSeconds(30), new BigDecimal("-40"), new BigDecimal("90"), 1_000, 350_000, 2);
        fx.at(at(DAY1, "15:10:04"));
        assertThatThrownBy(() -> fx.push(fx.ingest(settings), CHARGER, 22_000, List.of(
                sample(at(DAY1, "15:00:03"), 1, 1), sample(at(DAY1, "15:05:03"), 2, 2),
                sample(at(DAY1, "15:10:03"), 3, 3))))
                .isInstanceOf(BatchTooLargeException.class)
                .satisfies(e -> assertThat(((BatchTooLargeException) e).getMaxBatchSize()).isEqualTo(2));
        assertThat(fx.store.transactions).isZero();
    }

    @Test
    void anyInvalidSampleRejectsTheWholeBatchWithEveryErrorAndTheServerTime() {
        fx.at(at(DAY1, "15:10:04"));
        Map<String, Object> bad = sample(at(DAY1, "15:05:02"), 2, -5);
        bad.put("timestamp", "2026-11-26T15:30:00Z");
        assertThatThrownBy(() -> fx.push(CHARGER, 22_000,
                sample(at(DAY1, "15:00:03"), 1, 1),
                bad,
                sample(at(DAY1, "15:10:03"), -1, 3)))
                .isInstanceOf(InvalidSamplesException.class)
                .satisfies(e -> {
                    InvalidSamplesException ex = (InvalidSamplesException) e;
                    assertThat(ex.getServerTime()).isEqualTo(Instant.parse(at(DAY1, "15:10:04")));
                    assertThat(ex.getErrors()).extracting(SampleError::index, SampleError::code).containsExactly(
                            org.assertj.core.groups.Tuple.tuple(1, ValidationCode.FUTURE_TIMESTAMP),
                            org.assertj.core.groups.Tuple.tuple(1, ValidationCode.NEGATIVE_ENERGY),
                            org.assertj.core.groups.Tuple.tuple(2, ValidationCode.NEGATIVE_SEQUENCE));
                });
        assertThat(fx.store.transactions).isZero();
        assertThat(fx.store.allRevisions(CHARGER)).isEmpty();
    }

    @Test
    void emptySamplesIsAnInvalidRequest() {
        fx.at(at(DAY1, "15:10:04"));
        assertThatThrownBy(() -> fx.push(CHARGER, 22_000))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void rerunOfTheUnitOfWorkGivesIdenticalResultsAndOneStoredBatch() {
        fx.store.rerunEachTransaction = true;
        IngestResult first = firstPush();
        fx.at(at(DAY1, "19:15:20"));
        IngestResult replay = fx.push(CHARGER, 22_000,
                sample(at(DAY1, "15:00:03"), 1001, 100_000),
                sample(at(DAY1, "15:15:02"), 1004, 103_900));
        assertThat(replay.samples()).containsExactly(
                new SampleResult(0, Instant.parse(at(DAY1, "15:00:00")), 1001, SampleOutcome.DUPLICATE, java.util.Set.of()),
                new SampleResult(1, Instant.parse(at(DAY1, "15:15:00")), 1004, SampleOutcome.CREATED, java.util.Set.of()));
        assertThat(replay.summary()).isEqualTo(new IngestCounts(2, 1, 1, 0, 0));
        assertThat(fx.store.allBatches(CHARGER)).hasSize(2);
        assertThat(fx.store.allRevisions(CHARGER)).hasSize(4);
        assertThat(first.summary()).isEqualTo(new IngestCounts(3, 3, 0, 0, 0));
    }

    @Test
    void chargerInfoAfterFirstPushHasRatingAndFirmware() {
        firstPush();
        ChargerInfo info = fx.queries().charger(CHARGER);
        assertThat(info.ratedPowerW()).isEqualTo(22_000);
        assertThat(info.firmwareVersion()).isEqualTo("2.4.1");
        assertThat(info.ratedPowerChangedAt()).isNull();
        assertThat(info.lastPushAt()).isEqualTo(Instant.parse(at(DAY1, "15:10:04")));
    }

    @Test
    void missingOrAbsurdRatingFallsBackToTheRegisteredRatingAndTheJumpCheckUsesIt() {
        firstPush();
        // 4 100 Wh in 5 minutes is far above 22 kW (1 833 Wh per interval): the jump is checked against 22 kW
        fx.at(at(DAY1, "15:15:04"));
        IngestResult missing = fx.push(CHARGER, null, sample(at(DAY1, "15:15:03"), 1004, 107_000));
        assertThat(missing.samples().get(0).flags()).contains(QualityFlag.RATED_POWER_INVALID,
                QualityFlag.IMPLAUSIBLE_JUMP);
        assertThat(fx.store.allRevisions(CHARGER)).last()
                .satisfies(r -> assertThat(r.ratedPowerW()).isEqualTo(22_000));

        fx.at(at(DAY1, "15:20:04"));
        IngestResult absurd = fx.push(CHARGER, 1_000_000_000, sample(at(DAY1, "15:20:03"), 1005, 108_000));
        assertThat(absurd.samples().get(0).flags()).contains(QualityFlag.RATED_POWER_INVALID);
        assertThat(absurd.samples().get(0).flags()).doesNotContain(QualityFlag.IMPLAUSIBLE_JUMP,
                QualityFlag.RATED_POWER_CHANGED);
        assertThat(fx.store.allRevisions(CHARGER)).last()
                .satisfies(r -> assertThat(r.ratedPowerW()).isEqualTo(22_000));

        ChargerInfo info = fx.queries().charger(CHARGER);
        assertThat(info.ratedPowerW()).isEqualTo(22_000);
        assertThat(info.ratedPowerChangedAt()).isNull();
    }

    @Test
    void jumpCheckIsSkippedWhenNoValidRatingIsKnownYet() {
        fx.at(at(DAY1, "15:10:04"));
        IngestResult result = fx.push(CHARGER, null,
                sample(at(DAY1, "15:00:03"), 1, 100_000),
                sample(at(DAY1, "15:05:03"), 2, 110_000));
        assertThat(result.samples().get(1).flags()).contains(QualityFlag.RATED_POWER_INVALID);
        assertThat(result.samples().get(1).flags()).doesNotContain(QualityFlag.IMPLAUSIBLE_JUMP);
        assertThat(fx.store.allRevisions(CHARGER)).allSatisfy(r -> assertThat(r.ratedPowerW()).isNull());
        assertThat(fx.queries().charger(CHARGER).ratedPowerW()).isNull();
    }

    @Test
    void modifiedConfigAppliesToTheNextIngestWithoutARestart() {
        fx.at(at(DAY1, "15:10:04"));
        IngestServiceImpl service = service();
        service.modified(config(Map.of("maxBatchSize", 1)));
        assertThatThrownBy(() -> fx.push(service, CHARGER, 22_000, List.of(
                sample(at(DAY1, "15:00:03"), 1, 1), sample(at(DAY1, "15:05:03"), 2, 2))))
                .isInstanceOf(BatchTooLargeException.class);

        service.modified(config(Map.of("maxBatchSize", 2)));
        IngestResult accepted = fx.push(service, CHARGER, 22_000, List.of(
                sample(at(DAY1, "15:00:03"), 1, 1), sample(at(DAY1, "15:05:03"), 2, 2)));
        assertThat(accepted.summary().created()).isEqualTo(2);
    }

    @Test
    void modifiedConfigMapsDurationsAndTemperatureBoundsOntoTheValidation() {
        fx.at(at(DAY1, "15:10:04"));
        IngestServiceImpl service = service();
        service.modified(config(Map.of("futureToleranceSeconds", 60L, "temperatureMaxC", 30.0,
                "maxSampleAge", "P30D")));

        // 116 s ahead: beyond the configured 60 s tolerance
        assertThatThrownBy(() -> fx.push(service, CHARGER, 22_000,
                List.of(sample(at(DAY1, "15:12:00"), 1, 1))))
                .isInstanceOf(InvalidSamplesException.class)
                .satisfies(e -> assertThat(((InvalidSamplesException) e).getErrors())
                        .extracting(SampleError::code).containsExactly(ValidationCode.FUTURE_TIMESTAMP));

        // 31 days old: beyond the configured P30D
        assertThatThrownBy(() -> fx.push(service, CHARGER, 22_000,
                List.of(sample("2026-10-26T15:00:00Z", 1, 1))))
                .isInstanceOf(InvalidSamplesException.class)
                .satisfies(e -> assertThat(((InvalidSamplesException) e).getErrors())
                        .extracting(SampleError::code).containsExactly(ValidationCode.TIMESTAMP_TOO_OLD));

        // 31.5 C with a 30 C upper bound: stored and flagged
        IngestResult hot = fx.push(service, CHARGER, 22_000, List.of(sample(at(DAY1, "15:10:03"), 2, 100_000)));
        assertThat(hot.samples().get(0).flags()).contains(QualityFlag.TEMPERATURE_OUT_OF_RANGE);
    }

    @Test
    void invalidConfigIsIgnoredAndThePreviousSettingsStayInForce() {
        fx.at(at(DAY1, "15:10:04"));
        IngestServiceImpl service = service();
        service.modified(config(Map.of("maxBatchSize", 2)));

        // minimum above maximum is an invalid configuration
        service.modified(config(Map.of("maxBatchSize", 1, "temperatureMinC", 50.0, "temperatureMaxC", 40.0)));
        // an unparseable duration is an invalid configuration too
        service.modified(config(Map.of("maxBatchSize", 1, "maxSampleAge", "ninety days")));

        IngestResult result = fx.push(service, CHARGER, 22_000, List.of(
                sample(at(DAY1, "15:00:03"), 1, 1), sample(at(DAY1, "15:05:03"), 2, 2)));
        assertThat(result.summary().created()).isEqualTo(2);
    }

    /** An ingest service on the fixture's store, its clock at the fixture's current server time. */
    private IngestServiceImpl service() {
        return new IngestServiceImpl(fx.store, Clock.fixed(fx.serverNow, ZoneOffset.UTC),
                ValidationSettings.defaults());
    }

    /** A {@link ValidationConfig} with the given attribute values; every other attribute keeps its default. */
    private static ValidationConfig config(Map<String, Object> overrides) {
        return (ValidationConfig) Proxy.newProxyInstance(ValidationConfig.class.getClassLoader(),
                new Class<?>[] {ValidationConfig.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "annotationType" -> ValidationConfig.class;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "ValidationConfig(test)";
                    default -> overrides.containsKey(method.getName())
                            ? overrides.get(method.getName()) : method.getDefaultValue();
                });
    }

    @Test
    void invalidRatingIsFlaggedFallsBackAndRatingCanBeSetLater() {
        fx.at(at(DAY1, "15:10:04"));
        IngestResult noRating = fx.push(CHARGER, null, sample(at(DAY1, "15:00:03"), 1, 100_000));
        assertThat(noRating.samples().get(0).flags()).contains(QualityFlag.RATED_POWER_INVALID);
        assertThat(fx.queries().charger(CHARGER).ratedPowerW()).isNull();

        fx.at(at(DAY1, "15:15:04"));
        IngestResult absurd = fx.push(CHARGER, 1_000_000_000, sample(at(DAY1, "15:05:03"), 2, 100_100));
        assertThat(absurd.samples().get(0).flags()).contains(QualityFlag.RATED_POWER_INVALID);

        // first valid rating: not a change
        fx.at(at(DAY1, "15:20:04"));
        IngestResult first = fx.push(CHARGER, 22_000, sample(at(DAY1, "15:10:03"), 3, 100_200));
        assertThat(first.samples().get(0).flags()).doesNotContain(QualityFlag.RATED_POWER_CHANGED,
                QualityFlag.RATED_POWER_INVALID);
        assertThat(fx.queries().charger(CHARGER).ratedPowerChangedAt()).isNull();
    }

    @Test
    void deratingIsFlaggedUpdatesTheRegistryAndStoresTheEffectiveRating() {
        firstPush();
        fx.at(at(DAY1, "15:25:04"));
        IngestResult derated = fx.push(CHARGER, 11_000, sample(at(DAY1, "15:15:03"), 2000, 104_000));
        assertThat(derated.samples().get(0).flags()).contains(QualityFlag.RATED_POWER_CHANGED);
        ChargerInfo info = fx.queries().charger(CHARGER);
        assertThat(info.ratedPowerW()).isEqualTo(11_000);
        assertThat(info.ratedPowerChangedAt()).isEqualTo(Instant.parse(at(DAY1, "15:25:04")));
        assertThat(fx.store.allRevisions(CHARGER)).last()
                .satisfies(r -> assertThat(r.ratedPowerW()).isEqualTo(11_000));
    }

    @Test
    void registerDecreaseAndImplausibleJumpAreFlaggedAgainstTheBelief() {
        fx.at(at(DAY1, "15:10:04"));
        fx.push(CHARGER, 22_000,
                sample(at(DAY1, "15:00:03"), 1, 100_000),
                sample(at(DAY1, "15:05:03"), 2, 101_000),
                sample(at(DAY1, "15:10:03"), 3, 102_000));

        fx.at(at(DAY1, "15:15:04"));
        IngestResult decrease = fx.push(CHARGER, 22_000, sample(at(DAY1, "15:15:03"), 4, 90_000));
        assertThat(decrease.samples().get(0).flags()).contains(QualityFlag.REGISTER_DECREASE);

        fx.at(at(DAY1, "15:20:04"));
        IngestResult jump = fx.push(CHARGER, 22_000, sample(at(DAY1, "15:20:03"), 5, 200_000));
        assertThat(jump.samples().get(0).flags()).contains(QualityFlag.IMPLAUSIBLE_JUMP);
    }

    @Test
    void neighboursInsideTheSameBackfillBatchAreUsedNotTheStaleStoredReading() {
        fx.at(at(DAY1, "15:10:04"));
        fx.push(CHARGER, 22_000, sample(at(DAY1, "15:00:03"), 1, 100_000));
        // one batch with a spike at 15:10 between two plausible readings: 1 000 Wh per interval
        fx.at(at(DAY1, "15:30:04"));
        IngestResult backfill = fx.push(CHARGER, 22_000,
                sample(at(DAY1, "15:05:03"), 2, 101_000),
                sample(at(DAY1, "15:10:03"), 3, 130_000),
                sample(at(DAY1, "15:15:03"), 4, 102_000));
        assertThat(backfill.samples().get(1).flags()).contains(QualityFlag.IMPLAUSIBLE_JUMP,
                QualityFlag.REGISTER_DECREASE);
        assertThat(backfill.samples().get(0).flags()).doesNotContain(QualityFlag.IMPLAUSIBLE_JUMP);
    }

    @Test
    void temperatureAndMissingFieldsAreFlagged() {
        fx.at(at(DAY1, "15:10:04"));
        IngestResult result = fx.push(CHARGER, 22_000,
                sample(at(DAY1, "15:00:03"), 1, 100_000, 95.0),
                sample(at(DAY1, "15:05:03"), 2, null, 30.0),
                sample(at(DAY1, "15:10:03"), 3, 100_500, null));
        assertThat(result.samples().get(0).flags()).containsExactly(QualityFlag.TEMPERATURE_OUT_OF_RANGE);
        assertThat(result.samples().get(1).flags()).containsExactly(QualityFlag.MISSING_ENERGY);
        assertThat(result.samples().get(2).flags()).containsExactly(QualityFlag.MISSING_TEMPERATURE);
        assertThat(result.summary().flagged()).isEqualTo(3);
    }

    @Test
    void clockDriftBeyondThirtySecondsIsFlaggedAndSnapped() {
        fx.at(at(DAY1, "15:10:04"));
        IngestResult result = fx.push(CHARGER, 22_000,
                sample(at(DAY1, "15:00:50"), 1, 100_000),
                sample(at(DAY1, "15:05:10"), 2, 101_000));
        assertThat(result.samples().get(0).intervalStart()).isEqualTo(Instant.parse(at(DAY1, "15:00:00")));
        assertThat(result.samples().get(0).flags()).contains(QualityFlag.CLOCK_DRIFT);
        assertThat(result.samples().get(1).flags()).doesNotContain(QualityFlag.CLOCK_DRIFT);
    }

    @Test
    void outOfOrderSequenceAgainstTheStoredBeliefIsFlagged() {
        firstPush();
        fx.at(at(DAY1, "15:30:04"));
        IngestResult result = fx.push(CHARGER, 22_000, sample(at(DAY1, "15:05:02"), 900, 101_200));
        assertThat(result.samples().get(0).outcome()).isEqualTo(SampleOutcome.CREATED);
        assertThat(result.samples().get(0).flags()).contains(QualityFlag.OUT_OF_ORDER_SEQUENCE);
    }

    @Test
    void sequenceResetIsFlaggedForALaterIntervalWithALowerSequence() {
        firstPush();
        fx.at(at(DAY1, "15:30:04"));
        fx.push(CHARGER, 22_000, sample(at(DAY1, "15:15:02"), 5_000, 103_000));
        fx.at(at(DAY1, "15:40:04"));
        IngestResult reset = fx.push(CHARGER, 22_000, sample(at(DAY1, "15:35:02"), 3, 104_000));
        assertThat(reset.samples().get(0).flags()).contains(QualityFlag.SEQUENCE_RESET);
    }

    @Test
    void duplicateAndConflictDoNotMoveTheRegisterOrSequenceBookkeeping() {
        firstPush();
        fx.at(at(DAY1, "15:30:04"));
        IngestResult result = fx.push(CHARGER, 22_000,
                sample(at(DAY1, "15:00:03"), 1001, 999_999),
                sample(at(DAY1, "15:10:03"), 1003, 102_900));
        assertThat(outcomes(result)).containsExactly(SampleOutcome.CONFLICT, SampleOutcome.DUPLICATE);
        assertThat(fx.store.allRevisions(CHARGER)).hasSize(3);
        assertThat(fx.store.maxSourceSeq(CHARGER)).isEqualTo(1003L);
        assertThat(fx.store.maxSeqInterval(CHARGER)).isEqualTo(Instant.parse(at(DAY1, "15:10:00")));
        assertThat(fx.queries().charger(CHARGER).lastPushAt()).isEqualTo(Instant.parse(at(DAY1, "15:30:04")));
    }

    @Test
    void sequenceResetInsideOneBatchIsFlaggedAgainstEarlierSamplesOfTheBatch() {
        fx.at(at(DAY1, "15:10:04"));
        IngestResult result = fx.push(CHARGER, 22_000,
                sample(at(DAY1, "15:05:03"), 50, 100_100),
                sample(at(DAY1, "15:10:03"), 3, 100_200),
                sample(at(DAY1, "15:15:03"), 51, 100_300));
        assertThat(result.samples().get(0).flags()).doesNotContain(QualityFlag.SEQUENCE_RESET);
        assertThat(result.samples().get(1).flags()).contains(QualityFlag.SEQUENCE_RESET);
        assertThat(result.samples().get(2).flags()).doesNotContain(QualityFlag.SEQUENCE_RESET);
        assertThat(fx.store.maxSourceSeq(CHARGER)).isEqualTo(51L);
    }

    @Test
    void ingestResultIsReturnedWithTheRecordedAtOfTheBatch() {
        IngestResult result = firstPush();
        assertThat(result.recordedAt()).isEqualTo(Instant.parse(at(DAY1, "15:10:04")));
        assertThat(result.batchId()).isPositive();
    }

    @Test
    void ingestRequestNeedsAtLeastOneSample() {
        assertThatThrownBy(() -> fx.ingest().ingest(new IngestRequest(CHARGER, null, List.of())))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void revisionsAreImmutableAndCarryTheEffectiveRating() {
        firstPush();
        Revision stored = fx.store.allRevisions(CHARGER).get(0);
        assertThat(stored.ratedPowerW()).isEqualTo(22_000);
        assertThat(stored.batchId()).isEqualTo(1L);
    }
}
