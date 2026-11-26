package telemetry.api;

/** The request is unusable as a whole: {@code 400}. Nothing was stored. */
public class InvalidRequestException extends TelemetryException {

    private static final long serialVersionUID = 1L;

    public InvalidRequestException(String message) {
        super(message);
    }
}
