package telemetry.store.mysql;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import telemetry.api.ChargerInfo;
import telemetry.spi.ChargerRegistry;

/** JDBC implementation of {@link ChargerRegistry} over the {@code charger} table (ADR 0008, 0011, 0013). */
@Component(service = ChargerRegistry.class)
public class JdbcChargerRegistry implements ChargerRegistry {

    @Reference(target = "(dataSourceName=telemetry)")
    private DataSource dataSource;

    @Override
    public Optional<ChargerInfo> find(String chargerId) {
        Objects.requireNonNull(chargerId, "chargerId");
        return Sql.read(dataSource, c -> {
            try (PreparedStatement statement = Sql.prepare(c,
                    "SELECT " + Rows.CHARGER_INFO_COLUMNS + " FROM charger WHERE id = ?")) {
                statement.setString(1, chargerId);
                try (ResultSet rs = statement.executeQuery()) {
                    return rs.next() ? Optional.of(Rows.charger(rs)) : Optional.empty();
                }
            }
        });
    }

    @Override
    public List<ChargerInfo> list(String afterId, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1: " + limit);
        }
        return Sql.read(dataSource, c -> {
            String sql = "SELECT " + Rows.CHARGER_INFO_COLUMNS + " FROM charger"
                    + (afterId == null ? "" : " WHERE id > ?")
                    + " ORDER BY id ASC LIMIT ?";
            try (PreparedStatement statement = Sql.prepare(c, sql)) {
                int index = 1;
                if (afterId != null) {
                    statement.setString(index++, afterId);
                }
                statement.setInt(index, limit);
                List<ChargerInfo> chargers = new ArrayList<>();
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        chargers.add(Rows.charger(rs));
                    }
                }
                return chargers;
            }
        });
    }
}
