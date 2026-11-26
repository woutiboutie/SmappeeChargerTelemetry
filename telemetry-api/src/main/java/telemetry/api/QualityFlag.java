package telemetry.api;

/**
 * Data-quality annotations attached to a stored revision (ADR 0005, 0006, 0013, 0003, 0002).
 *
 * <p>Flags are an audit annotation evaluated at ingestion. They are never rewritten later.
 */
public enum QualityFlag {
    /** Register lower than the believed value of the nearest earlier interval, or higher than the nearest later one. */
    REGISTER_DECREASE,
    /** Increase versus the nearest earlier interval exceeds the effective rating times elapsed time. */
    IMPLAUSIBLE_JUMP,
    /** Reported rating missing or outside the sanity range; last valid rating used or jump check skipped. */
    RATED_POWER_INVALID,
    /** Reported rating differs from the registered one (for example derating). */
    RATED_POWER_CHANGED,
    /** Temperature outside the configured operating range. */
    TEMPERATURE_OUT_OF_RANGE,
    /** Timestamp was snapped to the 5-minute grid by more than the configured drift tolerance. */
    CLOCK_DRIFT,
    /** Sequence lower than the current belief's sequence for the same interval. */
    OUT_OF_ORDER_SEQUENCE,
    /** Sequence lower than the charger's highest sequence so far, for a later interval: a counter reset. */
    SEQUENCE_RESET,
    /** Energy not present in the sample (informational). */
    MISSING_ENERGY,
    /** Temperature not present in the sample (informational). */
    MISSING_TEMPERATURE
}
