package telemetry.rest;

import javax.ws.rs.ext.MessageBodyReader;
import javax.ws.rs.ext.MessageBodyWriter;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsApplicationSelect;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsExtension;

import com.fasterxml.jackson.jaxrs.json.JacksonJsonProvider;

/**
 * Jackson message body provider for {@code application/json}, using {@link TelemetryJson#MAPPER}. The whiteboard
 * only accepts an extension whose service interfaces are JAX-RS extension types, so it is registered as both a
 * reader and a writer.
 */
@JaxrsExtension
@JaxrsApplicationSelect(RestApplication.SELECT)
@Component(service = {MessageBodyReader.class, MessageBodyWriter.class})
public class TelemetryJsonProvider extends JacksonJsonProvider {

    public TelemetryJsonProvider() {
        super(TelemetryJson.MAPPER);
    }
}
