/**
 * Exported contract of the telemetry backend.
 *
 * <p>Immutable records, service interfaces and error types shared by the REST adapter, the core
 * implementation and the storage SPI. Carries no framework or database dependency (ADR 0009).
 */
@Export
@Version("1.0.0")
package telemetry.api;

import org.osgi.annotation.bundle.Export;
import org.osgi.annotation.versioning.Version;
