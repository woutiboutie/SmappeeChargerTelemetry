package telemetry.simulator;

import java.util.Map;

/** Per-container messiness profile (ADR 0012, default compose setup). */
public enum Profile {
    /** Only clock drift and rare missing temperature. */
    CLEAN(Map.of(
            Fault.CLOCK_DRIFT, 0.01,
            Fault.NO_TEMPERATURE, 0.005)),

    /** Offline periods, overlapping replays, corrections and a derate period. */
    FLAKY(Map.of(
            Fault.OFFLINE, 0.02,
            Fault.REPLAY_OVERLAP, 0.25,
            Fault.CORRECTION, 0.03,
            Fault.DERATE, 0.01,
            Fault.CLOCK_DRIFT, 0.005,
            Fault.NO_TEMPERATURE, 0.005)),

    /** Meter swaps, jumps, negatives, malformed payloads, hot readings and bad ratings. */
    GARBAGE(Map.of(
            Fault.METER_SWAP, 0.003,
            Fault.JUMP, 0.01,
            Fault.NEGATIVE, 0.01,
            Fault.MALFORMED, 0.05,
            Fault.HOT, 0.02,
            Fault.BAD_RATING, 0.05,
            Fault.CLOCK_DRIFT, 0.02,
            Fault.NO_TEMPERATURE, 0.02));

    private final Map<Fault, Double> defaults;

    Profile(Map<Fault, Double> defaults) {
        this.defaults = defaults;
    }

    /** Probability of each fault that is not zero under this profile. */
    public Map<Fault, Double> defaultProbabilities() {
        return defaults;
    }
}
