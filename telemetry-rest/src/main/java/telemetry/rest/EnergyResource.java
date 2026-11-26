package telemetry.rest;

import java.time.Instant;

import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsApplicationSelect;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsResource;

import telemetry.api.EnergyService;

/** {@code GET /api/v1/chargers/{id}/energy?from&to[&asOf]} (ADR 0007). */
@Component(service = EnergyResource.class)
@JaxrsResource
@JaxrsApplicationSelect(RestApplication.SELECT)
@Path("/chargers/{chargerId}/energy")
public class EnergyResource {

    @Reference
    volatile EnergyService energy;

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response energy(@PathParam("chargerId") String chargerId, @QueryParam("from") String from,
                           @QueryParam("to") String to, @QueryParam("asOf") String asOf) {
        RequestParams.requireReadableChargerId(chargerId);
        Instant start = RequestParams.requiredInstant("from", from);
        Instant end = RequestParams.requiredInstant("to", to);
        Instant at = RequestParams.optionalInstant("asOf", asOf);
        return Response.ok(Bodies.EnergyBody.of(energy.energy(chargerId, start, end, at))).build();
    }
}
