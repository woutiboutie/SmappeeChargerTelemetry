package telemetry.api;

/**
 * A component health probe. Any bundle may register one; the REST health resource reports {@code 503} when
 * any registered check is unhealthy. REST thereby never depends on the storage bundle (ADR 0009).
 */
public interface HealthCheck {

    /** Short name used in the health report, for example {@code database}. */
    String name();

    /** Returns true when the component can serve requests. Must not throw. */
    boolean healthy();
}
