package telemetry.api;

/**
 * The {@code charger} object of a push, as core parsed it (ADR 0013).
 *
 * @param ratedPowerW reported rating if it was an integer inside the sanity range, otherwise {@code null}
 * @param firmwareVersion optional firmware string, or {@code null}
 */
public record ChargerMetadata(Integer ratedPowerW, String firmwareVersion) {

    public ChargerMetadata {
        if (ratedPowerW != null && ratedPowerW <= 0) {
            throw new IllegalArgumentException("ratedPowerW must be > 0 when present: " + ratedPowerW);
        }
    }
}
