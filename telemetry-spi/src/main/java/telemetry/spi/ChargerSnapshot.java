package telemetry.spi;

import java.time.Instant;

/**
 * The charger row as read under its lock, plus the transaction time stamped for this batch.
 *
 * <p>Null semantics: {@code registeredRatedPowerW} is null until a valid rating was stored; {@code maxSourceSeq} and
 * {@code maxSeqInterval} are null for a charger without revisions; {@code lastPushAt} is null before the first
 * committed batch (a charger registered by this very transaction has all of these null).
 *
 * @param chargerId the charger
 * @param registeredRatedPowerW last valid registered rating (ADR 0013), or null
 * @param ratedPowerChangedAt when the registered rating last changed, or null
 * @param firmwareVersion last reported firmware version, or null
 * @param maxSourceSeq highest source sequence seen for this charger (ADR 0002), or null
 * @param maxSeqInterval interval that highest sequence was emitted for, or null
 * @param lastPushAt recordedAt of the last committed batch, or null
 * @param recordedAt transaction time for this batch, stamped after the lock, monotonic per charger (ADR 0006)
 */
public record ChargerSnapshot(String chargerId, Integer registeredRatedPowerW, Instant ratedPowerChangedAt,
                              String firmwareVersion, Long maxSourceSeq, Instant maxSeqInterval,
                              Instant lastPushAt, Instant recordedAt) {
}
