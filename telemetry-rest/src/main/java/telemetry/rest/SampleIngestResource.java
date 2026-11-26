package telemetry.rest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;

import javax.ws.rs.Consumes;
import javax.ws.rs.POST;
import javax.ws.rs.PathParam;
import javax.ws.rs.Path;
import javax.ws.rs.Produces;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.HttpHeaders;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;

import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsApplicationSelect;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsResource;
import org.osgi.service.metatype.annotations.AttributeDefinition;
import org.osgi.service.metatype.annotations.Designate;
import org.osgi.service.metatype.annotations.ObjectClassDefinition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import telemetry.api.BatchTooLargeException;
import telemetry.api.IngestRequest;
import telemetry.api.IngestResult;
import telemetry.api.IngestService;
import telemetry.api.InvalidRequestException;
import telemetry.api.InvalidSamplesException;
import telemetry.api.UnknownChargerException;

/**
 * {@code POST /api/v1/chargers/{chargerId}/samples}: one push, one batch (ADR 0004). The resource checks the
 * transport (content type, id, body size, JSON shape), hands the raw samples to core, and maps the committed
 * result to the {@code 200} shape of architecture section 3.
 */
@Component(service = SampleIngestResource.class, configurationPid = "telemetry.rest",
        configurationPolicy = ConfigurationPolicy.OPTIONAL)
@Designate(ocd = SampleIngestResource.Config.class)
@JaxrsResource
@JaxrsApplicationSelect(RestApplication.SELECT)
@Path("/chargers/{chargerId}/samples")
public class SampleIngestResource {

    /** Transport limits of the REST adapter (config PID {@code telemetry.rest}). */
    @ObjectClassDefinition(name = "Telemetry REST",
            description = "Transport limits of the REST adapter. Batch size limits live in telemetry.validation.")
    public @interface Config {

        @AttributeDefinition(name = "Maximum body bytes",
                description = "Largest accepted push body in bytes, checked while the body is read (413 above it).")
        long maxBodyBytes() default DEFAULT_MAX_BODY_BYTES;
    }

    static final long DEFAULT_MAX_BODY_BYTES = 1_048_576L;

    /** Raw payload characters written to the DEBUG log of a rejected push (ADR 0004). */
    static final int PAYLOAD_PREVIEW_CHARS = 512;

    private static final Logger LOG = LoggerFactory.getLogger(SampleIngestResource.class);

    @Reference
    volatile IngestService ingestService;

    volatile long maxBodyBytes = DEFAULT_MAX_BODY_BYTES;

    @Activate
    void activate(Config config) {
        maxBodyBytes = config.maxBodyBytes();
    }

    @Modified
    void modified(Config config) {
        maxBodyBytes = config.maxBodyBytes();
    }

    @POST
    @Produces(MediaType.APPLICATION_JSON)
    public Response ingest(@PathParam("chargerId") String chargerId, @Context HttpHeaders headers,
                           InputStream body) throws IOException {
        byte[] bytes = null;
        try {
            requireJson(headers);
            if (!RequestParams.isValidChargerId(chargerId)) {
                throw new ProblemException(400, ProblemType.INVALID_REQUEST,
                        "chargerId must match ^[A-Za-z0-9._-]{1,64}$");
            }
            bytes = readLimited(body, maxBodyBytes);
            IngestBodyParser.Parsed parsed = IngestBodyParser.parse(bytes);
            IngestResult result = ingestService.ingest(
                    new IngestRequest(chargerId, parsed.charger(), parsed.samples()));
            return Response.ok(Bodies.IngestBody.of(result)).build();
        } catch (RuntimeException e) {
            logRejection(chargerId, bytes, e);
            throw e;
        }
    }

    /**
     * Logs a rejected push with charger id, request size, status and reason codes (ADR 0004). The raw payload
     * goes to DEBUG only, truncated. Failures that are not rejections (503, unexpected) are logged elsewhere.
     */
    void logRejection(String chargerId, byte[] bytes, RuntimeException e) {
        int status;
        String reasons;
        if (e instanceof ProblemException p) {
            status = p.getStatus();
            reasons = p.getType().name();
        } else if (e instanceof InvalidSamplesException s) {
            status = 422;
            reasons = s.getErrors().stream().map(err -> err.code().name()).distinct()
                    .collect(Collectors.joining(","));
        } else if (e instanceof InvalidRequestException) {
            status = 400;
            reasons = "INVALID_REQUEST";
        } else if (e instanceof BatchTooLargeException) {
            status = 413;
            reasons = "BATCH_TOO_LARGE";
        } else if (e instanceof UnknownChargerException) {
            status = 404;
            reasons = "UNKNOWN_CHARGER";
        } else {
            return;
        }
        String size = bytes == null ? "unread (limit " + maxBodyBytes + ")" : String.valueOf(bytes.length);
        LOG.info("Rejected push chargerId={} sizeBytes={} status={} reasons={} detail={}",
                loggableId(chargerId), size, status, reasons, e.getMessage());
        if (bytes != null && LOG.isDebugEnabled()) {
            String text = new String(bytes, 0, Math.min(bytes.length, PAYLOAD_PREVIEW_CHARS * 4),
                    StandardCharsets.UTF_8);
            String preview = text.length() > PAYLOAD_PREVIEW_CHARS
                    ? text.substring(0, PAYLOAD_PREVIEW_CHARS) + "..." : text;
            LOG.debug("Rejected push chargerId={} payload(truncated)={}", loggableId(chargerId),
                    preview.replaceAll("[\\p{Cntrl}]", "?"));
        }
    }

    /** Ids come from the client: keep only the safe characters so a log line cannot be forged. */
    static String loggableId(String chargerId) {
        if (chargerId == null) {
            return "null";
        }
        String safe = chargerId.replaceAll("[^A-Za-z0-9._-]", "?");
        return safe.length() > 64 ? safe.substring(0, 64) + "..." : safe;
    }

    /** {@code 415} unless the body is declared as {@code application/json}. */
    static void requireJson(HttpHeaders headers) {
        MediaType type = headers == null ? null : headers.getMediaType();
        if (type == null || !"application".equalsIgnoreCase(type.getType())
                || !"json".equalsIgnoreCase(type.getSubtype())) {
            throw new ProblemException(415, ProblemType.UNSUPPORTED_MEDIA_TYPE,
                    "Content-Type must be application/json");
        }
    }

    /** Reads the body and stops as soon as it exceeds {@code limit} bytes (413). */
    byte[] readLimited(InputStream in, long limit) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > limit) {
                throw new ProblemException(413, ProblemType.BODY_TOO_LARGE,
                        "request body exceeds maxBodyBytes (" + limit + " bytes)");
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }
}
