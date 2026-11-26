/**
 * Private implementation of the telemetry backend: ingest, read queries and energy derivation.
 *
 * <p>Pure rules (validation, plausibility, classification, effective rating, energy) are plain Java; the DS
 * components {@link telemetry.core.IngestServiceImpl}, {@link telemetry.core.ReadingQueryServiceImpl} and
 * {@link telemetry.core.EnergyServiceImpl} wire them to the storage SPI. Not exported (ADR 0009).
 */
package telemetry.core;
