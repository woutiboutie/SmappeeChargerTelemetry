package telemetry.rest;

/**
 * A problem detected by the REST adapter itself (unparseable body, bad query parameter, body too large).
 * Mapped to {@code application/problem+json} by {@link ProblemExceptionMapper}.
 */
final class ProblemException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int status;
    private final ProblemType type;

    ProblemException(int status, ProblemType type, String detail) {
        super(detail);
        this.status = status;
        this.type = type;
    }

    int getStatus() {
        return status;
    }

    ProblemType getType() {
        return type;
    }
}
