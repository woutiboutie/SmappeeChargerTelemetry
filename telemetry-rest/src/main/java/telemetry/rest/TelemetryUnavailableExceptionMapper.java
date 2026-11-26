package telemetry.rest;

import javax.ws.rs.core.Context;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.UriInfo;
import javax.ws.rs.ext.ExceptionMapper;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsExtension;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsApplicationSelect;
import telemetry.api.TelemetryUnavailableException;

/** Maps {@code TelemetryUnavailableException} to {@code 503} with {@code Retry-After} (ADR 0010, 0011). */
@JaxrsExtension
@JaxrsApplicationSelect(RestApplication.SELECT)
@Component(service = ExceptionMapper.class)
public class TelemetryUnavailableExceptionMapper implements ExceptionMapper<TelemetryUnavailableException> {

    @Context
    UriInfo uriInfo;

    @Override
    public Response toResponse(TelemetryUnavailableException e) {
        return Problem.of(503, ProblemType.UNAVAILABLE, e.getMessage(), uriInfo)
                .respond()
                .header("Retry-After", RetryAfter.seconds(e.getRetryAfter()))
                .build();
    }
}
