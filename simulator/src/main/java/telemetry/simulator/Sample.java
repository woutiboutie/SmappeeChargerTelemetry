package telemetry.simulator;

import java.time.Instant;

/**
 * One emitted sample (a new interval or a correction).
 *
 * @param interval    the 5-minute grid label this sample describes (never sent on the wire)
 * @param timestamp   the reported timestamp (grid label plus any clock drift)
 * @param sequence    the charger's monotonically increasing emission counter (ADR 0002)
 * @param energyWh    the meter register value (may be negative or implausible when a fault is injected)
 * @param temperatureC the temperature, or null when omitted
 */
public record Sample(Instant interval, Instant timestamp, long sequence, long energyWh, Double temperatureC) {
}
