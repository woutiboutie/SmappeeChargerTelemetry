package telemetry.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static telemetry.rest.JsonSupport.json;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import javax.ws.rs.core.HttpHeaders;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import telemetry.api.IngestCounts;
import telemetry.api.IngestRequest;
import telemetry.api.IngestResult;
import telemetry.api.IngestService;
import telemetry.api.SampleOutcome;
import telemetry.api.SampleResult;

class SampleIngestResourceTest {

    private static final String PUSH = "{\"charger\":{\"ratedPowerW\":22000},\"samples\":["
            + "{\"timestamp\":\"2026-11-26T14:00:02Z\",\"sequence\":18234,\"energyWh\":1564630,\"temperatureC\":31.5},"
            + "{}]}";

    private IngestService ingest;
    private SampleIngestResource resource;

    @BeforeEach
    void setUp() {
        ingest = mock(IngestService.class);
        resource = new SampleIngestResource();
        resource.ingestService = ingest;
    }

    private static HttpHeaders headers(MediaType type) {
        HttpHeaders headers = mock(HttpHeaders.class);
        when(headers.getMediaType()).thenReturn(type);
        return headers;
    }

    private static HttpHeaders jsonHeaders() {
        return headers(MediaType.APPLICATION_JSON_TYPE);
    }

    private static ByteArrayInputStream body(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void acceptsPushAndMapsCommittedResultToTheResponseShape() throws Exception {
        var result = new IngestResult(7L, Instant.parse("2026-11-26T19:15:20Z"), new IngestCounts(2, 1, 0, 1, 0),
                List.of(new SampleResult(0, Instant.parse("2026-11-26T14:00:00Z"), 18234L, SampleOutcome.CREATED,
                                Set.of()),
                        new SampleResult(1, Instant.parse("2026-11-26T14:05:00Z"), 18235L, SampleOutcome.CONFLICT,
                                Set.of())));
        when(ingest.ingest(any())).thenReturn(result);

        Response response = resource.ingest("charger-001", jsonHeaders(), body(PUSH));

        assertThat(response.getStatus()).isEqualTo(200);
        var captor = ArgumentCaptor.forClass(IngestRequest.class);
        verify(ingest).ingest(captor.capture());
        IngestRequest sent = captor.getValue();
        assertThat(sent.chargerId()).isEqualTo("charger-001");
        assertThat(sent.charger()).containsEntry("ratedPowerW", 22000);
        assertThat(sent.samples()).hasSize(2);
        assertThat(sent.samples().get(1)).isEqualTo(java.util.Map.of());

        var node = json(response.getEntity());
        assertThat(node.get("batchId").asLong()).isEqualTo(7L);
        assertThat(node.get("recordedAt").asText()).isEqualTo("2026-11-26T19:15:20Z");
        assertThat(node.get("summary").get("created").asInt()).isEqualTo(1);
        assertThat(node.get("summary").get("conflict").asInt()).isEqualTo(1);
        assertThat(node.get("samples").get(0).get("outcome").asText()).isEqualTo("CREATED");
        assertThat(node.get("samples").get(1).get("sourceSequence").asLong()).isEqualTo(18235L);
    }

    @Test
    void contentTypeMustBeApplicationJson() {
        assertThatThrownBy(() -> resource.ingest("charger-001", headers(MediaType.TEXT_PLAIN_TYPE), body(PUSH)))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.getStatus()).isEqualTo(415));
        assertThatThrownBy(() -> resource.ingest("charger-001", headers(null), body(PUSH)))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.getStatus()).isEqualTo(415));
        verifyNoInteractions(ingest);
    }

    @Test
    void chargerIdPatternIsCheckedOnIngest() {
        assertThatThrownBy(() -> resource.ingest("bad id!", jsonHeaders(), body(PUSH)))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.getStatus()).isEqualTo(400));
        verifyNoInteractions(ingest);
    }

    @Test
    void bodyLimitIsEnforcedWhileReading() {
        resource.maxBodyBytes = 10;

        assertThatThrownBy(() -> resource.ingest("charger-001", jsonHeaders(), body(PUSH)))
                .isInstanceOfSatisfying(ProblemException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(413);
                    assertThat(e.getType()).isEqualTo(ProblemType.BODY_TOO_LARGE);
                });
        verifyNoInteractions(ingest);
    }

    @Test
    void bodyExactlyAtTheLimitIsAccepted() throws Exception {
        resource.maxBodyBytes = PUSH.getBytes(StandardCharsets.UTF_8).length;
        when(ingest.ingest(any())).thenReturn(new IngestResult(1L, Instant.parse("2026-11-26T14:00:00Z"),
                new IngestCounts(2, 2, 0, 0, 0), List.of(
                        new SampleResult(0, Instant.parse("2026-11-26T14:00:00Z"), 1L, SampleOutcome.CREATED, Set.of()),
                        new SampleResult(1, Instant.parse("2026-11-26T14:05:00Z"), 2L, SampleOutcome.CREATED, Set.of()))));

        assertThat(resource.ingest("charger-001", jsonHeaders(), body(PUSH)).getStatus()).isEqualTo(200);
    }

    @Test
    void malformedBodiesAreBadRequestsBeforeCore() {
        for (String bad : new String[] {"", "{", "{\"samples\":\"x\"}", "{\"samples\":[]}", "[1,2]"}) {
            assertThatThrownBy(() -> resource.ingest("charger-001", jsonHeaders(), body(bad)))
                    .as(bad)
                    .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.getStatus()).isEqualTo(400));
        }
        verifyNoInteractions(ingest);
    }

    @Test
    void sampleLevelProblemsAreLeftToCore() throws Exception {
        when(ingest.ingest(any())).thenReturn(new IngestResult(1L, Instant.parse("2026-11-26T14:00:00Z"),
                new IngestCounts(1, 1, 0, 0, 0), List.of(
                        new SampleResult(0, Instant.parse("2026-11-26T14:00:00Z"), 1L, SampleOutcome.CREATED, Set.of()))));

        resource.ingest("charger-001", jsonHeaders(), body("{\"samples\":[{\"energyWh\":\"abc\"}]}"));

        var captor = ArgumentCaptor.forClass(IngestRequest.class);
        verify(ingest).ingest(captor.capture());
        assertThat(captor.getValue().samples().get(0)).isEqualTo(java.util.Map.of("energyWh", "abc"));
    }

    @Test
    void rejectedPushIsRethrownUnchangedAfterBeingLogged() {
        assertThatThrownBy(() -> resource.ingest("bad id!", jsonHeaders(), body(PUSH)))
                .isInstanceOf(ProblemException.class)
                .satisfies(e -> assertThat(((ProblemException) e).getStatus()).isEqualTo(400));
        verifyNoInteractions(ingest);
    }

    @Test
    void logsOnlyTheSafeCharactersOfAnId() {
        assertThat(SampleIngestResource.loggableId("ok-1.2_x")).isEqualTo("ok-1.2_x");
        assertThat(SampleIngestResource.loggableId("a\r\nFORGED line")).isEqualTo("a??FORGED?line");
        assertThat(SampleIngestResource.loggableId(null)).isEqualTo("null");
        assertThat(SampleIngestResource.loggableId("x".repeat(100))).hasSize(67).endsWith("...");
    }
}
