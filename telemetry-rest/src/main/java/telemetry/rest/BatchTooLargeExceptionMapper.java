package telemetry.rest;

import javax.ws.rs.core.Context;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.UriInfo;
import javax.ws.rs.ext.ExceptionMapper;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsExtension;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsApplicationSelect;
import telemetry.api.BatchTooLargeException;

/** Maps {@code BatchTooLargeException} to {@code 413}. */
@JaxrsExtension
@JaxrsApplicationSelect(RestApplication.SELECT)
@Component(service = ExceptionMapper.class)
public class BatchTooLargeExceptionMapper implements ExceptionMapper<BatchTooLargeException> {

    @Context
    UriInfo uriInfo;

    @Override
    public Response toResponse(BatchTooLargeException e) {
        return Problem.of(413, ProblemType.BATCH_TOO_LARGE, e.getMessage(), uriInfo).respond().build();
    }
}
