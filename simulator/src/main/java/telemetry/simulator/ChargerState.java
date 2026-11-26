package telemetry.simulator;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Everything needed to continue as the same device (ADR 0012): persisted to state.json, written atomically.
 * Fields are package-private and mapped by field visibility, see {@link Json#STATE_MAPPER}.
 */
final class ChargerState {
    /** Format version of state.json. */
    int version = 1;

    /** Sequence the next emission will get. Monotonic per charger, never reused. */
    long nextSequence = 1;

    /** Meter register in Wh, the value a reading at the next interval would report. */
    long register;

    /** Grid label of the last interval generated (measured), or null before the first. */
    Instant lastInterval;

    /** Push offset in seconds after the push boundary, chosen once and persisted. */
    Integer pushOffsetSeconds;

    /** Power in watts per interval of the current charging session; empty while idle. */
    List<Integer> sessionPlan = new ArrayList<>();

    /** Index of the next entry of {@link #sessionPlan}. */
    int sessionIndex;

    /** Intervals still to pass without any uplink push. */
    int offlineRemaining;

    /** Intervals still to pass with a reduced rated power. */
    int deratedRemaining;

    /** Samples measured but not yet acknowledged, oldest first. Write-ahead: present before the first send. */
    ArrayDeque<Sample> buffer = new ArrayDeque<>();

    /** The last acknowledged samples, oldest first. Source for REPLAY_OVERLAP and CORRECTION. */
    ArrayDeque<Sample> acked = new ArrayDeque<>();
}
