package telemetry.rest;

import javax.ws.rs.core.Application;

import org.osgi.service.component.annotations.Component;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsApplicationBase;
import org.osgi.service.jaxrs.whiteboard.propertytypes.JaxrsName;

/** The JAX-RS application that serves everything under {@code /api/v1}. */
@JaxrsApplicationBase("api/v1")
@JaxrsName(RestApplication.NAME)
@Component(service = Application.class)
public class RestApplication extends Application {

    /** Name of this application in the whiteboard; resources and extensions select it by this name. */
    public static final String NAME = "telemetry";

    /** Filter that selects this application for resources and extensions. */
    public static final String SELECT = "(osgi.jaxrs.name=" + NAME + ")";
}
