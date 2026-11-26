package telemetry.store.mysql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import telemetry.api.HealthCheck;

/**
 * Reports the database as healthy when a trivial statement succeeds on a pooled connection. Never throws (ADR 0009).
 */
@Component(service = HealthCheck.class)
public class DatabaseHealthCheck implements HealthCheck {

    @Reference(target = "(dataSourceName=telemetry)")
    private DataSource dataSource;

    @Override
    public String name() {
        return "database";
    }

    @Override
    public boolean healthy() {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = Sql.prepare(connection, "SELECT 1");
             ResultSet rs = statement.executeQuery()) {
            return rs.next() && rs.getInt(1) == 1;
        } catch (SQLException | RuntimeException e) {
            return false;
        }
    }
}
