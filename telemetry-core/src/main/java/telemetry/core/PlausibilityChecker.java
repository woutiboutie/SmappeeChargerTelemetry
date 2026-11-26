package telemetry.core;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;
import telemetry.api.QualityFlag;
import telemetry.api.Sample;

/**
 * Tier-2 plausibility flags of one CREATED sample (ADR 0005). Samples are stored whatever their flags; the flags are
 * an audit annotation evaluated against the belief known at ingestion. The rating flags (RATED_POWER_INVALID,
 * RATED_POWER_CHANGED) belong to the batch and are added by the caller.
 */
final class PlausibilityChecker {

    private PlausibilityChecker() {
    }

    /**
     * @param sample the CREATED sample
     * @param index its position in the request
     * @param effectiveW effective rating of the batch, or null when none is known (jump check skipped)
     * @param settings thresholds
     * @param storedMaxSeq highest sequence the charger has sent so far, or null (ADR 0002)
     * @param storedMaxSeqInterval interval that highest sequence was emitted for, or null
     * @param window the merged belief the neighbours are looked up in
     */
    static EnumSet<QualityFlag> check(Sample sample, int index, Integer effectiveW, ValidationSettings settings,
                                      Long storedMaxSeq, Instant storedMaxSeqInterval, BeliefWindow window) {
        EnumSet<QualityFlag> flags = EnumSet.noneOf(QualityFlag.class);
        Instant interval = sample.intervalStart();

        if (sample.energyWh() == null) {
            flags.add(QualityFlag.MISSING_ENERGY);
        } else {
            long energy = sample.energyWh();
            Optional<BeliefWindow.Point> prev = window.earlier(interval);
            Optional<BeliefWindow.Point> next = window.later(interval);
            if (prev.isPresent() && energy < prev.get().energyWh()) {
                flags.add(QualityFlag.REGISTER_DECREASE);
            }
            if (next.isPresent() && energy > next.get().energyWh()) {
                flags.add(QualityFlag.REGISTER_DECREASE);
            }
            if (prev.isPresent() && effectiveW != null && exceedsRating(prev.get(), energy, interval, effectiveW)) {
                flags.add(QualityFlag.IMPLAUSIBLE_JUMP);
            }
        }

        if (sample.temperatureC() == null) {
            flags.add(QualityFlag.MISSING_TEMPERATURE);
        } else if (sample.temperatureC().compareTo(settings.temperatureMin()) < 0
                || sample.temperatureC().compareTo(settings.temperatureMax()) > 0) {
            flags.add(QualityFlag.TEMPERATURE_OUT_OF_RANGE);
        }

        if (Duration.between(sample.reportedAt(), interval).abs().compareTo(settings.driftFlag()) > 0) {
            flags.add(QualityFlag.CLOCK_DRIFT);
        }

        if (window.hasGreaterSequenceAt(interval, sample.sequence(), index)) {
            flags.add(QualityFlag.OUT_OF_ORDER_SEQUENCE);
        }

        if (storedMaxSeq != null && sample.sequence() < storedMaxSeq
                && storedMaxSeqInterval != null && interval.isAfter(storedMaxSeqInterval)) {
            flags.add(QualityFlag.SEQUENCE_RESET);
        }
        return flags;
    }

    /** True when the increase since {@code prev} exceeds the rating times the elapsed time (no margin, ADR 0005). */
    private static boolean exceedsRating(BeliefWindow.Point prev, long energy, Instant interval, int ratedW) {
        long delta = energy - prev.energyWh();
        if (delta <= 0) {
            return false;
        }
        long elapsedSeconds = Duration.between(prev.intervalStart(), interval).getSeconds();
        BigInteger allowedTimesHour = BigInteger.valueOf(ratedW).multiply(BigInteger.valueOf(elapsedSeconds));
        return BigInteger.valueOf(delta).multiply(BigInteger.valueOf(3600)).compareTo(allowedTimesHour) > 0;
    }
}
