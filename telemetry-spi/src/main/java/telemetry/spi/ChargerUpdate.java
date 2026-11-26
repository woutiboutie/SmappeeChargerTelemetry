package telemetry.spi;

import java.time.Instant;
import telemetry.api.ChargerMetadata;

/**
 * Changes to the charger row at the end of an ingest transaction. A null component means "leave unchanged".
 * {@code last_push_at} is always set to the batch's {@code recordedAt} by the store, even for batches that
 * contain only duplicates (ADR 0008).
 *
 * @param ratedPowerW new valid registered rating, or null
 * @param ratedPowerChangedAt set together with a changed rating, or null (a first rating is not a change, ADR 0013)
 * @param firmwareVersion new firmware string of at most {@link ChargerMetadata#FIRMWARE_MAX_LENGTH} characters, or null
 * @param maxSourceSeq new highest sequence, or null
 * @param maxSeqInterval interval of the new highest sequence, or null
 */
public record ChargerUpdate(Integer ratedPowerW, Instant ratedPowerChangedAt, String firmwareVersion,
                            Long maxSourceSeq, Instant maxSeqInterval) {

    public ChargerUpdate {
        if (firmwareVersion != null && firmwareVersion.length() > ChargerMetadata.FIRMWARE_MAX_LENGTH) {
            throw new IllegalArgumentException("firmwareVersion must be at most "
                    + ChargerMetadata.FIRMWARE_MAX_LENGTH + " characters");
        }
    }
}
