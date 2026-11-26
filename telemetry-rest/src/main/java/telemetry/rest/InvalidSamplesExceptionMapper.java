package telemetry.rest;

import javax.ws.rs.core.Context;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.UriInfo;
import javax.ws.rs.ext.ExceptionMapper;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsExtension;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsApplicationSelect;
import telemetry.api.InvalidSamplesException;

/** Maps {@code InvalidSamplesException} to {@code 422} with every failing sample (ADR 0004). */
@JaxrsExtension
@JaxrsApplicationSelect(RestApplication.SELECT)
@Component(service = ExceptionMapper.class)
public class InvalidSamplesExceptionMapper implements ExceptionMapper<InvalidSamplesException> {

    @Context
    UriInfo uriInfo;

    @Override
    public Response toResponse(InvalidSamplesException e) {
        java.util.List<Problem.SampleErrorBody> errors = e.getErrors().stream()
                .map(err -> new Problem.SampleErrorBody(err.index(), err.field(), err.code(), err.message()))
                .toList();
        return Problem.withErrors(422, ProblemType.INVALID_SAMPLES, e.getMessage(), uriInfo, e.getServerTime(), errors)
                .respond()
                .build();
    }
}
