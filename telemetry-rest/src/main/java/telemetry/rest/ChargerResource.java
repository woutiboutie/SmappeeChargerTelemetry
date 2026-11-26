package telemetry.rest;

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

import telemetry.api.ReadingQueryService;

/** Charger registry and ingest history: {@code /chargers}, {@code /chargers/{id}}, {@code .../ingest-batches}. */
@Component(service = ChargerResource.class)
@JaxrsResource
@JaxrsApplicationSelect(RestApplication.SELECT)
@Path("/chargers")
public class ChargerResource {

    @Reference
    volatile ReadingQueryService queries;

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response list(@QueryParam("limit") String limit, @QueryParam("after") String after) {
        int size = RequestParams.limit(limit);
        return Response.ok(Bodies.ChargerPageBody.of(queries.chargers(size, RequestParams.cursor(after)))).build();
    }

    @GET
    @Path("{chargerId}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response one(@PathParam("chargerId") String chargerId) {
        RequestParams.requireReadableChargerId(chargerId);
        return Response.ok(Bodies.ChargerBody.of(queries.charger(chargerId))).build();
    }

    @GET
    @Path("{chargerId}/ingest-batches")
    @Produces(MediaType.APPLICATION_JSON)
    public Response ingestBatches(@PathParam("chargerId") String chargerId, @QueryParam("limit") String limit) {
        RequestParams.requireReadableChargerId(chargerId);
        int size = RequestParams.limit(limit);
        return Response.ok(Bodies.BatchListBody.of(queries.ingestBatches(chargerId, size))).build();
    }
}
