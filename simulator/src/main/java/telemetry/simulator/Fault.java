package telemetry.simulator;

/**
 * Messiness the simulator can inject (ADR 0012). Each fault has a probability per profile, overridable with the
 * environment variable {@code FAULT_<NAME>_PROBABILITY}. Per-interval faults are rolled once per emitted interval,
 * per-push faults once per push cycle.
 */
public enum Fault {
    /** Stop sending for a few intervals, then replay the buffer. */
    OFFLINE,
    /** Resend the last few acknowledged samples with a backlog flush. */
    REPLAY_OVERLAP,
    /** Re-emit a past interval with an adjusted value and a new sequence. */
    CORRECTION,
    /** The register restarts at zero or a random offset. */
    METER_SWAP,
    /** A large impossible energy increment. */
    JUMP,
    /** A negative energyWh in one sample. */
    NEGATIVE,
    /** An extra request with broken JSON, built from a copy, never from the buffer. */
    MALFORMED,
    /** Timestamps offset by a few seconds to ninety seconds. */
    CLOCK_DRIFT,
    /** The temperatureC field is omitted. */
    NO_TEMPERATURE,
    /** Temperature between 95 and 110 degrees. */
    HOT,
    /** ratedPowerW omitted, 0 or 5 000 000 in the push's charger object. */
    BAD_RATING,
    /** ratedPowerW halves for a while and the charger actually draws less. */
    DERATE;

    /** Name of the environment variable overriding this fault's probability. */
    public String envName() {
        return "FAULT_" + name() + "_PROBABILITY";
    }
}
