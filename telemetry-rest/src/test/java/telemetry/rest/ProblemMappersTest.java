package telemetry.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static telemetry.rest.JsonSupport.fieldNames;
import static telemetry.rest.JsonSupport.json;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import javax.ws.rs.NotAllowedException;
import javax.ws.rs.NotFoundException;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.UriInfo;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import telemetry.api.BatchTooLargeException;
import telemetry.api.InvalidRequestException;
import telemetry.api.InvalidSamplesException;
import telemetry.api.SampleError;
import telemetry.api.TelemetryUnavailableException;
import telemetry.api.UnknownChargerException;
import telemetry.api.ValidationCode;

/** Every failure becomes RFC 9457 problem+json with the right status, and none leaks internals. */
class ProblemMappersTest {

    private static final String PATH = "/api/v1/chargers/charger-003/samples";

    private UriInfo uriInfo;

    @BeforeEach
    void setUp() {
        uriInfo = mock(UriInfo.class);
        when(uriInfo.getRequestUri()).thenReturn(URI.create("http://localhost:8080" + PATH));
    }

    private void assertProblem(Response response, int status, String slug) throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getMediaType().toString()).isEqualTo("application/problem+json");
        var node = json(response.getEntity());
        assertThat(node.get("type").asText()).isEqualTo("https://telemetry.local/problems/" + slug);
        assertThat(node.get("status").asInt()).isEqualTo(status);
        assertThat(node.get("title").isTextual()).isTrue();
        assertThat(node.get("instance").asText()).isEqualTo(PATH);
        assertThat(node.get("serverTime").isTextual()).isTrue();
    }

    @Test
    void invalidSamplesListsEveryFailingSampleWith422() throws Exception {
        var error1 = new SampleError(7, "energyWh", ValidationCode.NEGATIVE_ENERGY, "must be >= 0");
        var error2 = new SampleError(31, "timestamp", ValidationCode.FUTURE_TIMESTAMP,
                "more than 300s ahead of server time");
        var exception = new InvalidSamplesException(Instant.parse("2026-11-26T14:05:01.402Z"), List.of(error1, error2));

        Response response = invalidSamples(exception);

        assertProblem(response, 422, "invalid-samples");
        var node = json(response.getEntity());
        assertThat(node.get("title").asText()).isEqualTo("Batch rejected: invalid samples");
        assertThat(node.get("serverTime").asText()).isEqualTo("2026-11-26T14:05:01.402Z");
        assertThat(node.get("errors")).hasSize(2);
        var first = node.get("errors").get(0);
        assertThat(fieldNames(first)).containsExactlyInAnyOrder("index", "field", "code", "message");
        assertThat(first.get("index").asInt()).isEqualTo(7);
        assertThat(first.get("code").asText()).isEqualTo("NEGATIVE_ENERGY");
        assertThat(node.get("errors").get(1).get("code").asText()).isEqualTo("FUTURE_TIMESTAMP");
    }

    private Response invalidSamples(InvalidSamplesException exception) {
        var mapper = new InvalidSamplesExceptionMapper();
        mapper.uriInfo = uriInfo;
        return mapper.toResponse(exception);
    }

    @Test
    void optionalMembersAreOmittedWhenAbsent() throws Exception {
        var mapper = new InvalidRequestExceptionMapper();
        mapper.uriInfo = uriInfo;

        var node = json(mapper.toResponse(new InvalidRequestException("nope")).getEntity());

        assertThat(fieldNames(node)).doesNotContain("errors", "correlationId");
        assertThat(node.get("detail").asText()).isEqualTo("nope");
    }

    @Test
    void invalidRequestIs400() throws Exception {
        var mapper = new InvalidRequestExceptionMapper();
        mapper.uriInfo = uriInfo;

        assertProblem(mapper.toResponse(new InvalidRequestException("range too long")), 400, "invalid-request");
    }

    @Test
    void batchTooLargeIs413() throws Exception {
        var mapper = new BatchTooLargeExceptionMapper();
        mapper.uriInfo = uriInfo;

        Response response = mapper.toResponse(new BatchTooLargeException(501, 500));

        assertProblem(response, 413, "batch-too-large");
        assertThat(json(response.getEntity()).get("detail").asText()).contains("501").contains("500");
    }

    @Test
    void unknownChargerIs404() throws Exception {
        var mapper = new UnknownChargerExceptionMapper();
        mapper.uriInfo = uriInfo;

        assertProblem(mapper.toResponse(new UnknownChargerException("ghost")), 404, "unknown-charger");
    }

    @Test
    void unavailableIs503WithRoundedUpRetryAfter() throws Exception {
        var mapper = new TelemetryUnavailableExceptionMapper();
        mapper.uriInfo = uriInfo;

        Response response = mapper.toResponse(new TelemetryUnavailableException("lock wait timeout",
                Duration.ofMillis(4200), null));

        assertProblem(response, 503, "unavailable");
        assertThat(response.getHeaderString("Retry-After")).isEqualTo("5");
        assertThat(RetryAfter.seconds(Duration.ZERO)).isEqualTo("1");
        assertThat(RetryAfter.seconds(Duration.ofSeconds(30))).isEqualTo("30");
    }

    @Test
    void adapterProblemsKeepTheirStatus() throws Exception {
        var mapper = new ProblemExceptionMapper();
        mapper.uriInfo = uriInfo;

        assertProblem(mapper.toResponse(new ProblemException(415, ProblemType.UNSUPPORTED_MEDIA_TYPE,
                "Content-Type must be application/json")), 415, "unsupported-media-type");
    }

    @Test
    void jaxRsRuntimeErrorsKeepTheirStatus() throws Exception {
        var mapper = new WebApplicationExceptionMapper();
        mapper.uriInfo = uriInfo;

        assertProblem(mapper.toResponse(new NotFoundException()), 404, "not-found");

        Response notAllowed = mapper.toResponse(new NotAllowedException(Response.status(405).header("Allow", "POST").build()));
        assertProblem(notAllowed, 405, "method-not-allowed");
        assertThat(notAllowed.getHeaderString("Allow")).isEqualTo("POST");
    }

    @Test
    void unexpectedFailureIs500WithCorrelationIdAndNoInternals() throws Exception {
        var mapper = new UnexpectedExceptionMapper();
        mapper.uriInfo = uriInfo;

        Response response = mapper.toResponse(new IllegalStateException("connection password=hunter2"));

        assertProblem(response, 500, "internal-error");
        var node = json(response.getEntity());
        assertThat(node.get("correlationId").asText()).matches("[0-9a-f-]{36}");
        String body = (String) response.getEntity();
        assertThat(body).doesNotContain("hunter2").doesNotContain("IllegalStateException")
                .doesNotContain("stack").doesNotContain("telemetry.rest");
    }
}
