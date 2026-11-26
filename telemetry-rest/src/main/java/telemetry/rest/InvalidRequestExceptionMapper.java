package telemetry.rest;

import javax.ws.rs.core.Context;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.UriInfo;
import javax.ws.rs.ext.ExceptionMapper;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsExtension;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsApplicationSelect;
import telemetry.api.InvalidRequestException;

/** Maps {@code InvalidRequestException} to {@code 400}. */
@JaxrsExtension
@JaxrsApplicationSelect(RestApplication.SELECT)
@Component(service = ExceptionMapper.class)
public class InvalidRequestExceptionMapper implements ExceptionMapper<InvalidRequestException> {

    @Context
    UriInfo uriInfo;

    @Override
    public Response toResponse(InvalidRequestException e) {
        return Problem.of(400, ProblemType.INVALID_REQUEST, e.getMessage(), uriInfo).respond().build();
    }
}
