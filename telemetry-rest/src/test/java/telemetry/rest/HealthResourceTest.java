package telemetry.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static telemetry.rest.JsonSupport.json;

import javax.ws.rs.core.Response;

import org.junit.jupiter.api.Test;

import telemetry.api.HealthCheck;

class HealthResourceTest {

    private static HealthCheck check(String name, boolean healthy) {
        HealthCheck check = mock(HealthCheck.class);
        when(check.name()).thenReturn(name);
        when(check.healthy()).thenReturn(healthy);
        return check;
    }

    @Test
    void noRegisteredChecksIsUp() throws Exception {
        Response response = new HealthResource().health();

        assertThat(response.getStatus()).isEqualTo(200);
        var node = json(response.getEntity());
        assertThat(node.get("status").asText()).isEqualTo("UP");
        assertThat(node.get("checks").isEmpty()).isTrue();
    }

    @Test
    void anyFailingCheckIs503WithRetryAfter() throws Exception {
        var health = new HealthResource();
        health.bindCheck(check("database", false));
        health.bindCheck(check("cache", true));

        Response response = health.health();

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeaderString("Retry-After")).isEqualTo(HealthResource.RETRY_AFTER_SECONDS);
        var node = json(response.getEntity());
        assertThat(node.get("status").asText()).isEqualTo("DOWN");
        assertThat(node.get("checks").get(0).get("name").asText()).isEqualTo("database");
        assertThat(node.get("checks").get(0).get("status").asText()).isEqualTo("DOWN");
        assertThat(node.get("checks").get(1).get("status").asText()).isEqualTo("UP");
    }

    @Test
    void healthyChecksAre200() {
        var health = new HealthResource();
        health.bindCheck(check("database", true));

        assertThat(health.health().getStatus()).isEqualTo(200);
    }

    @Test
    void throwingCheckCountsAsDownAndUnbindRemovesIt() {
        var health = new HealthResource();
        HealthCheck broken = mock(HealthCheck.class);
        when(broken.name()).thenReturn("broken");
        when(broken.healthy()).thenThrow(new IllegalStateException("boom"));
        health.bindCheck(broken);

        assertThat(health.health().getStatus()).isEqualTo(503);

        health.unbindCheck(broken);
        assertThat(health.health().getStatus()).isEqualTo(200);
    }
}
