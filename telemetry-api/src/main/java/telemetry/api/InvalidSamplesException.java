package telemetry.api;

import java.time.Instant;
import java.util.List;

/**
 * The request is well formed but at least one sample is unusable: {@code 422}. Nothing was stored.
 * Carries every failing sample, not only the first (ADR 0004).
 */
public class InvalidSamplesException extends TelemetryException {

    private static final long serialVersionUID = 1L;

    private final Instant serverTime;
    private final List<SampleError> errors;

    public InvalidSamplesException(Instant serverTime, List<SampleError> errors) {
        super(describe(errors));
        this.serverTime = Check.nonNull(serverTime, "serverTime");
        this.errors = Check.copy(errors, "errors");
        if (this.errors.isEmpty()) {
            throw new IllegalArgumentException("errors must not be empty");
        }
    }

    /** Server clock at rejection time, so a charger can see its own clock is off. */
    public Instant getServerTime() {
        return serverTime;
    }

    public List<SampleError> getErrors() {
        return errors;
    }

    private static String describe(List<SampleError> errors) {
        return "batch rejected: " + (errors == null ? 0 : errors.size()) + " invalid sample(s); no samples were stored";
    }
}
