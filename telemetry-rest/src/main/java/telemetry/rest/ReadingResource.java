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

import telemetry.api.ReadingQueryService;

/**
 * Belief queries (ADR 0001, 0008, 0011). A known charger without data answers {@code 200} with
 * {@code "reading": null}; an unknown charger answers {@code 404}.
 */
@Component(service = ReadingResource.class)
@JaxrsResource
@JaxrsApplicationSelect(RestApplication.SELECT)
@Path("/chargers/{chargerId}/readings")
public class ReadingResource {

    @Reference
    volatile ReadingQueryService queries;

    @GET
    @Path("latest")
    @Produces(MediaType.APPLICATION_JSON)
    public Response latest(@PathParam("chargerId") String chargerId) {
        RequestParams.requireReadableChargerId(chargerId);
        return Response.ok(Bodies.LatestBody.of(queries.latest(chargerId))).build();
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response series(@PathParam("chargerId") String chargerId, @QueryParam("from") String from,
                           @QueryParam("to") String to, @QueryParam("asOf") String asOf) {
        RequestParams.requireReadableChargerId(chargerId);
        Instant start = RequestParams.requiredInstant("from", from);
        Instant end = RequestParams.requiredInstant("to", to);
        Instant at = RequestParams.optionalInstant("asOf", asOf);
        return Response.ok(Bodies.ReadingSeriesBody.of(queries.readings(chargerId, start, end, at))).build();
    }

    @GET
    @Path("{intervalStart}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response one(@PathParam("chargerId") String chargerId, @PathParam("intervalStart") String intervalStart,
                        @QueryParam("asOf") String asOf) {
        RequestParams.requireReadableChargerId(chargerId);
        Instant interval = RequestParams.requiredPathInstant("intervalStart", intervalStart);
        Instant at = RequestParams.optionalInstant("asOf", asOf);
        return Response.ok(Bodies.ReadingAtBody.of(queries.reading(chargerId, interval, at))).build();
    }

    @GET
    @Path("{intervalStart}/history")
    @Produces(MediaType.APPLICATION_JSON)
    public Response history(@PathParam("chargerId") String chargerId, @PathParam("intervalStart") String intervalStart,
                            @QueryParam("limit") String limit) {
        RequestParams.requireReadableChargerId(chargerId);
        Instant interval = RequestParams.requiredPathInstant("intervalStart", intervalStart);
        int size = RequestParams.limit(limit);
        return Response.ok(Bodies.HistoryBody.of(queries.history(chargerId, interval, size))).build();
    }
}
