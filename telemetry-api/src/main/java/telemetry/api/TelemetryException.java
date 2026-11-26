package telemetry.api;

/**
 * Base class of the errors the backend reports on purpose. REST maps each subtype to one HTTP status.
 * Any other exception is an unexpected {@code 500}.
 */
public abstract class TelemetryException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    protected TelemetryException(String message) {
        super(message);
    }

    protected TelemetryException(String message, Throwable cause) {
        super(message, cause);
    }
}
