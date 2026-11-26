package telemetry.rest;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsExtension;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsExtensionSelect;

import com.fasterxml.jackson.jaxrs.json.JacksonJsonProvider;

/** Jackson message body provider for {@code application/json}, using {@link TelemetryJson#MAPPER}. */
@JaxrsExtension
@JaxrsExtensionSelect(RestApplication.SELECT)
@Component(service = TelemetryJsonProvider.class)
public class TelemetryJsonProvider extends JacksonJsonProvider {

    public TelemetryJsonProvider() {
        super(TelemetryJson.MAPPER);
    }
}
