/**
 * Storage SPI of the telemetry backend.
 *
 * <p>Core depends on this package and nothing below it. A storage bundle provides {@link telemetry.spi.SampleStore}
 * and {@link telemetry.spi.ChargerRegistry}. Depends on {@code telemetry.api} only (ADR 0009, 0010).
 */
@Export
@Version("1.0.0")
package telemetry.spi;

import org.osgi.annotation.bundle.Export;
import org.osgi.annotation.versioning.Version;
