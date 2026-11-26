package telemetry.rest;

import javax.ws.rs.core.Context;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.UriInfo;
import javax.ws.rs.ext.ExceptionMapper;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsExtension;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsApplicationSelect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Catch-all for unexpected failures: {@code 500} with a generic detail and a correlation id. The stack trace is
 * logged under that id and never sent to the client (ADR 0011).
 */
@JaxrsExtension
@JaxrsApplicationSelect(RestApplication.SELECT)
@Component(service = ExceptionMapper.class)
public class UnexpectedExceptionMapper implements ExceptionMapper<Throwable> {

    private static final Logger LOG = LoggerFactory.getLogger(UnexpectedExceptionMapper.class);

    @Context
    UriInfo uriInfo;

    @Override
    public Response toResponse(Throwable e) {
        String correlationId = java.util.UUID.randomUUID().toString();
        String path = uriInfo == null || uriInfo.getRequestUri() == null ? "?" : uriInfo.getRequestUri().getRawPath();
        LOG.error("Unhandled error correlationId={} path={}", correlationId, path, e);
        return Problem.unexpected(correlationId, uriInfo).respond().build();
    }
}
