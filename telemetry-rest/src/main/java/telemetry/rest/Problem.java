package telemetry.rest;

import java.net.URI;
import java.time.Instant;
import java.util.List;

import javax.ws.rs.core.Response;
import javax.ws.rs.core.UriInfo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;

import telemetry.api.ValidationCode;

/**
 * An RFC 9457 problem document (ADR 0011). Serialised once here so every error response has the same shape
 * and content type, {@code application/problem+json}.
 *
 * @param type problem type URI
 * @param title short, fixed summary of the problem type
 * @param status HTTP status code
 * @param detail explanation for this occurrence; never a stack trace
 * @param instance request path that failed
 * @param serverTime server clock at the time of the failure (ADR 0004)
 * @param errors per-sample errors, only for {@code 422}
 * @param correlationId reference to the log entry, only for unexpected {@code 500}
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Problem(String type, String title, int status, String detail, String instance, Instant serverTime,
                      List<SampleErrorBody> errors, String correlationId) {

    /** One failing sample of a {@code 422} response (ADR 0004). */
    public record SampleErrorBody(int index, String field, ValidationCode code, String message) {
    }

    static Problem of(int status, ProblemType type, String detail, UriInfo uriInfo) {
        return new Problem(type.uri(), type.title(), status, detail, instance(uriInfo), Instant.now(), null, null);
    }

    static Problem withErrors(int status, ProblemType type, String detail, UriInfo uriInfo, Instant serverTime,
                              List<SampleErrorBody> errors) {
        return new Problem(type.uri(), type.title(), status, detail, instance(uriInfo), serverTime, errors, null);
    }

    static Problem unexpected(String correlationId, UriInfo uriInfo) {
        return new Problem(ProblemType.INTERNAL_ERROR.uri(), ProblemType.INTERNAL_ERROR.title(), 500,
                "An unexpected error occurred. Quote the correlation id when reporting it.",
                instance(uriInfo), Instant.now(), null, correlationId);
    }

    /** Builder with the problem entity and content type set; callers add headers before {@code build()}. */
    Response.ResponseBuilder respond() {
        try {
            return Response.status(status).type("application/problem+json").entity(TelemetryJson.write(this));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("problem document cannot be serialised", e);
        }
    }

    private static String instance(UriInfo uriInfo) {
        if (uriInfo == null || uriInfo.getRequestUri() == null) {
            return null;
        }
        URI uri = uriInfo.getRequestUri();
        return uri.getRawPath();
    }
}
