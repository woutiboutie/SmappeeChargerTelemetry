package telemetry.rest;

/** The problem types the REST adapter produces (RFC 9457 {@code type} and {@code title}). */
enum ProblemType {
    MALFORMED_REQUEST("malformed-request", "Malformed request"),
    INVALID_REQUEST("invalid-request", "Invalid request"),
    UNKNOWN_CHARGER("unknown-charger", "Unknown charger"),
    BODY_TOO_LARGE("body-too-large", "Request body too large"),
    BATCH_TOO_LARGE("batch-too-large", "Batch too large"),
    UNSUPPORTED_MEDIA_TYPE("unsupported-media-type", "Unsupported media type"),
    INVALID_SAMPLES("invalid-samples", "Batch rejected: invalid samples"),
    UNAVAILABLE("unavailable", "Service unavailable"),
    NOT_FOUND("not-found", "Not found"),
    METHOD_NOT_ALLOWED("method-not-allowed", "Method not allowed"),
    HTTP_ERROR("http-error", "HTTP error"),
    INTERNAL_ERROR("internal-error", "Internal server error");

    private static final String BASE = "https://telemetry.local/problems/";

    private final String slug;
    private final String title;

    ProblemType(String slug, String title) {
        this.slug = slug;
        this.title = title;
    }

    String uri() {
        return BASE + slug;
    }

    String title() {
        return title;
    }
}
