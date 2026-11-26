package telemetry.api;

/**
 * Coverage of an energy range in readings (register values), not in intervals (ADR 0007).
 * Invariant: {@code presentReadings + missingReadings == expectedReadings}.
 *
 * @param expectedReadings labels from {@code from} to {@code to} inclusive, that is {@code (to - from) / 5 min + 1}
 * @param presentReadings labels with a stored energy value
 * @param missingReadings labels without one
 */
public record Coverage(int expectedReadings, int presentReadings, int missingReadings) {

    public Coverage {
        Check.nonNegative(expectedReadings, "expectedReadings");
        Check.nonNegative(presentReadings, "presentReadings");
        Check.nonNegative(missingReadings, "missingReadings");
        if ((long) presentReadings + missingReadings != expectedReadings) {
            throw new IllegalArgumentException("presentReadings + missingReadings must equal expectedReadings");
        }
    }
}
