package telemetry.api;

/**
 * One rejected sample inside a {@code 422} response (ADR 0004, 0011).
 *
 * @param index position of the sample in the request
 * @param field offending field name, or {@code null} when the rule concerns the sample as a whole
 * @param code the rule that was violated
 * @param message human-readable explanation
 */
public record SampleError(int index, String field, ValidationCode code, String message) {

    public SampleError {
        Check.nonNegative(index, "index");
        Check.nonNull(code, "code");
        Check.nonNull(message, "message");
    }
}
