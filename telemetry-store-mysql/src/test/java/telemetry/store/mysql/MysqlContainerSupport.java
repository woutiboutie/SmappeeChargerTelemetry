package telemetry.store.mysql;

import com.mysql.cj.jdbc.MysqlDataSource;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * One MySQL 8.4 container per test JVM, initialised by the MySQL image from {@code db/init/001-schema.sql} exactly as
 * the compose stack does. Tests isolate themselves with unique charger ids instead of recreating the database.
 */
final class MysqlContainerSupport {

    static final MySQLContainer<?> MYSQL;

    static {
        MYSQL = new MySQLContainer<>(DockerImageName.parse("mysql:8.4"))
                .withDatabaseName("telemetry")
                .withUsername("telemetry")
                .withPassword("telemetry")
                .withCopyFileToContainer(MountableFile.forHostPath(schemaScript()),
                        "/docker-entrypoint-initdb.d/001-schema.sql")
                .waitingFor(Wait.forLogMessage(".*ready for connections.*", 2));
        MYSQL.start();
    }

    private MysqlContainerSupport() {
    }

    /** The schema script of the repository, relative to the module directory (failsafe runs there). */
    static Path schemaScript() {
        for (String candidate : new String[] {"../db/init/001-schema.sql", "db/init/001-schema.sql"}) {
            Path path = Path.of(candidate).toAbsolutePath().normalize();
            if (Files.isRegularFile(path)) {
                return path;
            }
        }
        throw new IllegalStateException("db/init/001-schema.sql not found from " + Path.of("").toAbsolutePath());
    }

    /** A DataSource for the container. {@code extraParams} are JDBC URL parameters, for example {@code a=b&c=d}. */
    static MysqlDataSource dataSource(String extraParams) {
        String base = MYSQL.getJdbcUrl();
        String separator = base.contains("?") ? "&" : "?";
        String url = extraParams == null || extraParams.isEmpty() ? base : base + separator + extraParams;
        MysqlDataSource dataSource = new MysqlDataSource();
        dataSource.setURL(url);
        dataSource.setUser(MYSQL.getUsername());
        dataSource.setPassword(MYSQL.getPassword());
        return dataSource;
    }

    /** The default test DataSource: batched statements on, default session time zone. */
    static MysqlDataSource dataSource() {
        return dataSource("rewriteBatchedStatements=true");
    }

    /** A charger id that no other test uses; ids are ASCII, at most 64 characters. */
    static String newChargerId(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 12);
    }

    /** Sets the {@code @Reference} field of a DS component, as the framework would. */
    static void injectDataSource(Object component, javax.sql.DataSource dataSource) {
        try {
            Field field = component.getClass().getDeclaredField("dataSource");
            field.setAccessible(true);
            field.set(component, dataSource);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
