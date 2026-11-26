package telemetry.store.mysql;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;
import telemetry.api.ChargerInfo;
import telemetry.api.IngestBatch;
import telemetry.api.IngestCounts;
import telemetry.api.QualityFlag;
import telemetry.api.Reading;
import telemetry.api.Revision;
import telemetry.api.Sample;
import telemetry.spi.ChargerSnapshot;

/** Column lists and row mappers shared by the statements of this bundle. */
final class Rows {

    /** Columns of {@code sample_revision} read into a {@link Revision}. */
    static final String REVISION_COLUMNS = "charger_id, batch_id, recorded_at, rated_power_w, quality_flags, "
            + "interval_start, source_seq, energy_wh, temperature_c, reported_at";

    /** Columns read into a {@link Reading}. */
    static final String READING_COLUMNS = "interval_start, energy_wh, temperature_c, rated_power_w, source_seq, "
            + "recorded_at, quality_flags";

    /** Columns read into an {@link IngestBatch}. */
    static final String BATCH_COLUMNS = "id, received_at, sample_count, created_count, duplicate_count, "
            + "conflict_count, flagged_count";

    /** Columns read into a {@link ChargerInfo}. */
    static final String CHARGER_INFO_COLUMNS = "id, rated_power_w, rated_power_changed_at, firmware_version, "
            + "last_push_at";

    private Rows() {
    }

    static Revision revision(ResultSet rs) throws SQLException {
        Sample sample = new Sample(
                Sql.fromUtc(rs.getObject("reported_at", java.time.LocalDateTime.class)),
                Sql.readUtc(rs, "interval_start"),
                rs.getLong("source_seq"),
                nullableLong(rs, "energy_wh"),
                temperature(rs, "temperature_c"));
        return new Revision(
                rs.getString("charger_id"),
                rs.getLong("batch_id"),
                Sql.readUtc(rs, "recorded_at"),
                nullableInt(rs, "rated_power_w"),
                flags(rs),
                sample);
    }

    static Reading reading(ResultSet rs) throws SQLException {
        return new Reading(
                Sql.readUtc(rs, "interval_start"),
                nullableLong(rs, "energy_wh"),
                temperature(rs, "temperature_c"),
                nullableInt(rs, "rated_power_w"),
                rs.getLong("source_seq"),
                Sql.readUtc(rs, "recorded_at"),
                flags(rs));
    }

    static IngestBatch batch(ResultSet rs) throws SQLException {
        IngestCounts counts = new IngestCounts(
                rs.getInt("sample_count"),
                rs.getInt("created_count"),
                rs.getInt("duplicate_count"),
                rs.getInt("conflict_count"),
                rs.getInt("flagged_count"));
        return new IngestBatch(rs.getLong("id"), Sql.readUtc(rs, "received_at"), counts);
    }

    static ChargerInfo charger(ResultSet rs) throws SQLException {
        return new ChargerInfo(
                rs.getString("id"),
                nullableInt(rs, "rated_power_w"),
                Sql.readUtc(rs, "rated_power_changed_at"),
                rs.getString("firmware_version"),
                Sql.readUtc(rs, "last_push_at"));
    }

    /** The locked charger row, as read by {@link JdbcChargerTransaction}. Column aliases come from the lock query. */
    static ChargerSnapshot snapshot(ResultSet rs, String chargerId) throws SQLException {
        return new ChargerSnapshot(
                chargerId,
                nullableInt(rs, "rated_power_w"),
                Sql.readUtc(rs, "rated_power_changed_at"),
                rs.getString("firmware_version"),
                nullableLong(rs, "max_source_seq"),
                Sql.readUtc(rs, "max_seq_interval"),
                Sql.readUtc(rs, "last_push_at"),
                Sql.readUtc(rs, "recorded_at"));
    }

    private static Set<QualityFlag> flags(ResultSet rs) throws SQLException {
        return Sql.decodeFlags(rs.getString("quality_flags"));
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static BigDecimal temperature(ResultSet rs, String column) throws SQLException {
        return rs.getBigDecimal(column);
    }
}
