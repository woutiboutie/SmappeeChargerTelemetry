package telemetry.store.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Health probe against the live container and against a closed port. */
class DatabaseHealthCheckIT {

    @Test
    void reportsHealthyWhenTheDatabaseAnswers() {
        DatabaseHealthCheck check = new DatabaseHealthCheck();
        MysqlContainerSupport.injectDataSource(check, MysqlContainerSupport.dataSource());

        assertThat(check.name()).isEqualTo("database");
        assertThat(check.healthy()).isTrue();
    }

    @Test
    void reportsUnhealthyWithoutThrowingWhenTheDatabaseIsDown() {
        DatabaseHealthCheck check = new DatabaseHealthCheck();
        com.mysql.cj.jdbc.MysqlDataSource down = new com.mysql.cj.jdbc.MysqlDataSource();
        down.setURL("jdbc:mysql://127.0.0.1:1/telemetry?connectTimeout=2000");
        down.setUser("nobody");
        down.setPassword("nobody");
        MysqlContainerSupport.injectDataSource(check, down);

        assertThat(check.healthy()).isFalse();
    }
}
