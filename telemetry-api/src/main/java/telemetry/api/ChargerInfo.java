package telemetry.api;

import java.time.Instant;

/**
 * Registry view of one charger (ADR 0013, 0008), as in {@code GET /chargers}.
 *
 * @param id charger id, case-sensitive
 * @param ratedPowerW last valid reported rating, or {@code null} if none is known yet
 * @param ratedPowerChangedAt when the rating last changed, or {@code null}
 * @param firmwareVersion last reported firmware version, or {@code null}
 * @param lastPushAt recordedAt of the last committed batch, or {@code null} before the first commit
 */
public record ChargerInfo(String id, Integer ratedPowerW, Instant ratedPowerChangedAt,
                          String firmwareVersion, Instant lastPushAt) {

    public ChargerInfo {
        Check.nonBlank(id, "id");
        if (ratedPowerW != null && ratedPowerW <= 0) {
            throw new IllegalArgumentException("ratedPowerW must be > 0 when present: " + ratedPowerW);
        }
    }
}
