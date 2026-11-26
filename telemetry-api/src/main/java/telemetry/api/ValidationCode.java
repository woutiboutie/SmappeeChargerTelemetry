package telemetry.api;

/**
 * Error codes for rejected requests and samples (ADR 0004, 0005, 0011).
 *
 * <p>Codes other than {@link #MALFORMED} are reported per sample in a {@code 422} response.
 */
public enum ValidationCode {
    /** Request-level only: not valid JSON, body not an object, or {@code samples} missing, empty or not an array. */
    MALFORMED,
    /** {@code timestamp} or {@code sequence} absent. */
    MISSING_FIELD,
    /** A field has the wrong JSON type, or an integer does not fit a signed 64-bit value. */
    INVALID_TYPE,
    /** Both {@code energyWh} and {@code temperatureC} absent. */
    NO_MEASUREMENT,
    /** {@code energyWh} below zero. */
    NEGATIVE_ENERGY,
    /** {@code sequence} below zero. */
    NEGATIVE_SEQUENCE,
    /** Timestamp more than the future tolerance after server time. */
    FUTURE_TIMESTAMP,
    /** Timestamp older than the maximum sample age. */
    TIMESTAMP_TOO_OLD,
    /** Temperature outside the physical range (sensor fault). */
    TEMPERATURE_NOT_PHYSICAL
}
