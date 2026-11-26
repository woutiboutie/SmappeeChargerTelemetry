/**
 * MySQL/JDBC implementation of the telemetry storage SPI (ADR 0009, 0010).
 *
 * <p>Private to the bundle. Components: {@link telemetry.store.mysql.JdbcSampleStore} (revisions, batches, belief),
 * {@link telemetry.store.mysql.JdbcChargerRegistry} (charger rows) and {@link telemetry.store.mysql.DatabaseHealthCheck}.
 * All SQL statements are plain JDBC {@code PreparedStatement}s against the schema in {@code db/init/001-schema.sql}.
 */
package telemetry.store.mysql;
