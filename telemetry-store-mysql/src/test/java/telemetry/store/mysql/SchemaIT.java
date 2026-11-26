package telemetry.store.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import telemetry.api.QualityFlag;

/** The schema the MySQL image created from db/init/001-schema.sql matches the data model (ADR 0001, 0002, 0010). */
class SchemaIT {

    @Test
    void qualityFlagSetHoldsExactlyTheApiFlags() throws SQLException {
        String columnType = scalar("SELECT COLUMN_TYPE FROM information_schema.COLUMNS"
                + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sample_revision' AND COLUMN_NAME = 'quality_flags'");
        assertThat(columnType).startsWith("set(");
        Set<String> inSchema = new HashSet<>();
        for (String value : columnType.substring(4, columnType.length() - 1).split(",")) {
            inSchema.add(value.trim().replace("'", ""));
        }
        Set<String> inApi = java.util.Arrays.stream(QualityFlag.values()).map(Enum::name).collect(Collectors.toSet());
        assertThat(inSchema).isEqualTo(inApi);
    }

    @Test
    void columnTypesMatchTheDataModel() throws SQLException {
        assertThat(columnType("sample_revision", "interval_start")).isEqualTo("datetime");
        assertThat(columnType("sample_revision", "recorded_at")).isEqualTo("datetime(6)");
        assertThat(columnType("sample_revision", "reported_at")).isEqualTo("datetime(3)");
        assertThat(columnType("sample_revision", "temperature_c")).isEqualTo("decimal(6,2)");
        assertThat(columnType("charger", "last_push_at")).isEqualTo("datetime(6)");
        assertThat(columnType("ingest_batch", "received_at")).isEqualTo("datetime(6)");
        assertThat(columnType("charger", "id")).isEqualTo("varchar(64)");
        assertThat(scalar("SELECT COLLATION_NAME FROM information_schema.COLUMNS"
                + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'charger' AND COLUMN_NAME = 'id'"))
                .isEqualTo("ascii_bin");
    }

    @Test
    void identityKeyAndQueryIndexesExist() throws SQLException {
        Set<String> indexes = new HashSet<>();
        try (Connection connection = MysqlContainerSupport.dataSource().getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT DISTINCT INDEX_NAME FROM information_schema.STATISTICS"
                             + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'sample_revision'");
             ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                indexes.add(rs.getString(1));
            }
        }
        assertThat(indexes).contains("uq_sample_identity", "ix_belief", "ix_latest");
        assertThat(uniqueColumns("sample_revision", "uq_sample_identity"))
                .containsExactly("charger_id", "interval_start", "source_seq");
        assertThat(uniqueColumns("charger", "PRIMARY")).containsExactly("id");
    }

    private static String columnType(String table, String column) throws SQLException {
        return scalar("SELECT COLUMN_TYPE FROM information_schema.COLUMNS"
                + " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = '" + table + "' AND COLUMN_NAME = '" + column + "'");
    }

    private static java.util.List<String> uniqueColumns(String table, String index) throws SQLException {
        java.util.List<String> columns = new java.util.ArrayList<>();
        try (Connection connection = MysqlContainerSupport.dataSource().getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COLUMN_NAME FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE()"
                             + " AND TABLE_NAME = ? AND INDEX_NAME = ? ORDER BY SEQ_IN_INDEX")) {
            statement.setString(1, table);
            statement.setString(2, index);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    columns.add(rs.getString(1));
                }
            }
        }
        return columns;
    }

    private static String scalar(String sql) throws SQLException {
        try (Connection connection = MysqlContainerSupport.dataSource().getConnection();
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rs = statement.executeQuery()) {
            assertThat(rs.next()).isTrue();
            return rs.getString(1);
        }
    }
}
