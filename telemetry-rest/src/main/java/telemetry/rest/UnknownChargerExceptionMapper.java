package telemetry.rest;

import javax.ws.rs.core.Context;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.UriInfo;
import javax.ws.rs.ext.ExceptionMapper;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsExtension;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsApplicationSelect;
import telemetry.api.UnknownChargerException;

/** Maps {@code UnknownChargerException} to {@code 404}. */
@JaxrsExtension
@JaxrsApplicationSelect(RestApplication.SELECT)
@Component(service = ExceptionMapper.class)
public class UnknownChargerExceptionMapper implements ExceptionMapper<UnknownChargerException> {

    @Context
    UriInfo uriInfo;

    @Override
    public Response toResponse(UnknownChargerException e) {
        return Problem.of(404, ProblemType.UNKNOWN_CHARGER, e.getMessage(), uriInfo).respond().build();
    }
}
