package telemetry.store.mysql;

/**
 * An unexpected database failure (constraint violation, malformed data, a bug). It is not a
 * {@link telemetry.api.TelemetryException}, so REST reports it as an unexpected {@code 500} (ADR 0011).
 */
final class StoreException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    StoreException(String message, Throwable cause) {
        super(message, cause);
    }
}
