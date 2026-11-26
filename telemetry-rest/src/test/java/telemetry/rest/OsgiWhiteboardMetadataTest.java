package telemetry.rest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Checks the whiteboard wiring as bnd generated it (OSGI-INF XML), because unit tests that call the classes
 * directly cannot see a wrong {@code osgi.jaxrs.*} property or a missing service interface.
 */
class OsgiWhiteboardMetadataTest {

    private static final String APPLICATION_SELECT = "(osgi.jaxrs.name=telemetry)";

    private static final List<String> RESOURCES = List.of("telemetry.rest.SampleIngestResource",
            "telemetry.rest.ChargerResource", "telemetry.rest.ReadingResource", "telemetry.rest.EnergyResource",
            "telemetry.rest.HealthResource");

    private static final List<String> EXTENSIONS = List.of("telemetry.rest.BatchTooLargeExceptionMapper",
            "telemetry.rest.InvalidRequestExceptionMapper", "telemetry.rest.InvalidSamplesExceptionMapper",
            "telemetry.rest.ProblemExceptionMapper", "telemetry.rest.TelemetryUnavailableExceptionMapper",
            "telemetry.rest.UnexpectedExceptionMapper", "telemetry.rest.UnknownChargerExceptionMapper",
            "telemetry.rest.WebApplicationExceptionMapper", "telemetry.rest.TelemetryJsonProvider");

    /** One DS component as bnd wrote it: its properties and the interfaces it provides. */
    private record Component(String name, Map<String, String> properties, List<String> provides) {
    }

    private static Map<String, Component> components() throws Exception {
        File dir = new File("target/classes/OSGI-INF");
        File[] files = dir.listFiles((d, n) -> n.endsWith(".xml"));
        assertThat(files).as("bnd must generate DS XML under %s", dir).isNotEmpty();
        Map<String, Component> result = new TreeMap<>();
        for (File file : files) {
            Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file);
            Element root = doc.getDocumentElement();
            Map<String, String> properties = new LinkedHashMap<>();
            NodeList props = root.getElementsByTagName("property");
            for (int i = 0; i < props.getLength(); i++) {
                Element p = (Element) props.item(i);
                properties.put(p.getAttribute("name"), p.getAttribute("value"));
            }
            List<String> provides = new ArrayList<>();
            NodeList provide = root.getElementsByTagName("provide");
            for (int i = 0; i < provide.getLength(); i++) {
                provides.add(((Element) provide.item(i)).getAttribute("interface"));
            }
            String name = root.getAttribute("name");
            result.put(name, new Component(name, properties, provides));
        }
        return result;
    }

    @Test
    void everyResourceSelectsTheTelemetryApplication() throws Exception {
        Map<String, Component> all = components();
        for (String name : RESOURCES) {
            Component c = all.get(name);
            assertThat(c).as("resource component %s", name).isNotNull();
            assertThat(c.properties()).as(name)
                    .containsEntry("osgi.jaxrs.resource", "true")
                    .containsEntry("osgi.jaxrs.application.select", APPLICATION_SELECT)
                    .doesNotContainKey("osgi.jaxrs.extension.select");
        }
    }

    @Test
    void everyExtensionSelectsTheTelemetryApplicationAndProvidesAnExtensionType() throws Exception {
        Map<String, Component> all = components();
        for (String name : EXTENSIONS) {
            Component c = all.get(name);
            assertThat(c).as("extension component %s", name).isNotNull();
            assertThat(c.properties()).as(name)
                    .containsEntry("osgi.jaxrs.extension", "true")
                    .containsEntry("osgi.jaxrs.application.select", APPLICATION_SELECT)
                    .doesNotContainKey("osgi.jaxrs.extension.select");
            assertThat(c.provides()).as("service interfaces of %s", name).anyMatch(i ->
                    i.equals("javax.ws.rs.ext.ExceptionMapper") || i.equals("javax.ws.rs.ext.MessageBodyWriter"));
        }
        assertThat(all.get("telemetry.rest.TelemetryJsonProvider").provides())
                .contains("javax.ws.rs.ext.MessageBodyReader", "javax.ws.rs.ext.MessageBodyWriter");
    }

    @Test
    void applicationIsServedUnderApiV1WithTheSelectedName() throws Exception {
        Component app = components().get("telemetry.rest.RestApplication");
        assertThat(app).isNotNull();
        assertThat(app.properties())
                .containsEntry("osgi.jaxrs.application.base", "api/v1")
                .containsEntry("osgi.jaxrs.name", "telemetry");
        assertThat(app.provides()).containsExactly("javax.ws.rs.core.Application");
    }

    @Test
    void everyApiExceptionMapperIsRegistered() throws Exception {
        Map<String, Component> all = components();
        long mappers = all.values().stream()
                .filter(c -> c.provides().contains("javax.ws.rs.ext.ExceptionMapper")).count();
        assertThat(mappers).isEqualTo(8);
    }
}
