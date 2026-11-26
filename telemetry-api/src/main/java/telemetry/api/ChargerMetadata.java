package telemetry.api;

/**
 * The {@code charger} object of a push, as core parsed it (ADR 0013).
 *
 * <p>Core parses leniently: a {@code ratedPowerW} that is not an integer in the sanity range, and a
 * {@code firmwareVersion} that is not a string or is longer than {@link #FIRMWARE_MAX_LENGTH} characters, are
 * passed on as {@code null} ("absent") and never reject the batch. The constructor enforces both bounds, so
 * core must apply them before constructing this record.
 *
 * @param ratedPowerW reported rating if it was an integer inside the sanity range, otherwise {@code null}
 * @param firmwareVersion optional firmware string of at most {@link #FIRMWARE_MAX_LENGTH} characters, or {@code null}
 */
public record ChargerMetadata(Integer ratedPowerW, String firmwareVersion) {

    /** Column bound of {@code charger.firmware_version}, VARCHAR(64) (ADR 0010). */
    public static final int FIRMWARE_MAX_LENGTH = 64;

    public ChargerMetadata {
        if (ratedPowerW != null && ratedPowerW <= 0) {
            throw new IllegalArgumentException("ratedPowerW must be > 0 when present: " + ratedPowerW);
        }
        if (firmwareVersion != null && firmwareVersion.length() > FIRMWARE_MAX_LENGTH) {
            throw new IllegalArgumentException("firmwareVersion must be at most " + FIRMWARE_MAX_LENGTH
                    + " characters: " + firmwareVersion.length());
        }
    }
}
