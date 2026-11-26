package telemetry.rest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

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

import telemetry.api.IngestRequest;
import telemetry.api.IngestResult;
import telemetry.api.IngestService;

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
        requireJson(headers);
        if (!RequestParams.isValidChargerId(chargerId)) {
            throw new ProblemException(400, ProblemType.INVALID_REQUEST,
                    "chargerId must match ^[A-Za-z0-9._-]{1,64}$");
        }
        byte[] bytes = readLimited(body, maxBodyBytes);
        IngestBodyParser.Parsed parsed = IngestBodyParser.parse(bytes);
        IngestResult result = ingestService.ingest(new IngestRequest(chargerId, parsed.charger(), parsed.samples()));
        return Response.ok(Bodies.IngestBody.of(result)).build();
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
