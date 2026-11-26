package telemetry.rest;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.Produces;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.osgi.service.component.annotations.ReferencePolicyOption;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsApplicationSelect;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import telemetry.api.HealthCheck;

/**
 * {@code GET /api/v1/health}: liveness plus every registered {@link HealthCheck}. Answers {@code 503} with
 * {@code Retry-After} when any check fails. REST does not know which component registered a check (ADR 0009).
 */
@Component(service = HealthResource.class)
@JaxrsResource
@JaxrsApplicationSelect(RestApplication.SELECT)
@Path("/health")
public class HealthResource {

    /** Seconds a client should wait before asking again while a dependency is down. */
    static final String RETRY_AFTER_SECONDS = "10";

    private static final Logger LOG = LoggerFactory.getLogger(HealthResource.class);

    private final List<HealthCheck> checks = new CopyOnWriteArrayList<>();

    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC,
            policyOption = ReferencePolicyOption.GREEDY)
    void bindCheck(HealthCheck check) {
        checks.add(check);
    }

    void unbindCheck(HealthCheck check) {
        checks.remove(check);
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response health() {
        List<Bodies.CheckBody> results = new ArrayList<>();
        boolean up = true;
        for (HealthCheck check : checks) {
            boolean healthy = evaluate(check);
            up &= healthy;
            results.add(new Bodies.CheckBody(nameOf(check), healthy ? "UP" : "DOWN"));
        }
        Bodies.HealthBody body = new Bodies.HealthBody(up ? "UP" : "DOWN", results);
        if (up) {
            return Response.ok(body).build();
        }
        return Response.status(503).entity(body).header("Retry-After", RETRY_AFTER_SECONDS)
                .type(MediaType.APPLICATION_JSON_TYPE).build();
    }

    private static boolean evaluate(HealthCheck check) {
        try {
            return check.healthy();
        } catch (RuntimeException e) {
            LOG.warn("Health check {} failed with an exception", nameOf(check), e);
            return false;
        }
    }

    private static String nameOf(HealthCheck check) {
        try {
            return check.name();
        } catch (RuntimeException e) {
            return check.getClass().getSimpleName();
        }
    }
}
