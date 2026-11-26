package telemetry.store.mysql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import telemetry.api.QualityFlag;
import telemetry.api.TelemetryUnavailableException;

/**
 * Shared JDBC helpers: time conversion, statement preparation, flag encoding and the translation of
 * {@link SQLException}s into api exceptions (ADR 0010, 0011).
 */
final class Sql {

    /** Per-statement timeout (ADR 0010). */
    static final int QUERY_TIMEOUT_SECONDS = 5;

    /** Total attempts of a unit of work when the database reports a deadlock (ADR 0010). */
    static final int MAX_ATTEMPTS = 3;

    /** Retry-After for lock-wait timeouts and unreachable databases. */
    static final Duration RETRY_AFTER = Duration.ofSeconds(5);

    /** Retry-After after the deadlock retries are used up. */
    static final Duration DEADLOCK_RETRY_AFTER = Duration.ofSeconds(1);

    /** Upper bound of the IN (...) lists, to stay far below the server's placeholder limit. */
    static final int IN_LIST_CHUNK = 500;

    private static final int ER_LOCK_WAIT_TIMEOUT = 1205;
    private static final int ER_LOCK_DEADLOCK = 1213;
    private static final int ER_QUERY_INTERRUPTED = 1317;

    private Sql() {
    }

    /** A statement with the store-wide query timeout. */
    static PreparedStatement prepare(Connection connection, String sql) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
        return statement;
    }

    /** Runs a read on a fresh pooled connection (autocommit, one statement per call). */
    static <T> T read(DataSource dataSource, SqlFunction<Connection, T> work) {
        try (Connection connection = dataSource.getConnection()) {
            return work.apply(connection);
        } catch (SQLException e) {
            throw readFailure(e);
        }
    }

    /** A JDBC call that may throw {@link SQLException}. */
    @FunctionalInterface
    interface SqlFunction<A, R> {
        R apply(A argument) throws SQLException;
    }

    /**
     * Instant to a DATETIME(6) value holding UTC. Null stays null. Sub-microsecond digits are floored, never rounded,
     * so a bound instant never moves later than the one asked for (Connector/J would otherwise round half-up).
     */
    static LocalDateTime toUtc(Instant instant) {
        return instant == null ? null
                : LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    /** DATETIME value holding UTC to an Instant. Null stays null. Independent of the JVM default time zone. */
    static Instant fromUtc(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    /** Sets a nullable DATETIME(6) / DATETIME parameter. */
    static void setUtc(PreparedStatement statement, int index, Instant instant) throws SQLException {
        if (instant == null) {
            statement.setNull(index, java.sql.Types.TIMESTAMP);
        } else {
            statement.setObject(index, toUtc(instant));
        }
    }

    /** Reads a nullable DATETIME column as a UTC instant. */
    static Instant readUtc(java.sql.ResultSet resultSet, String column) throws SQLException {
        return fromUtc(resultSet.getObject(column, LocalDateTime.class));
    }

    /** Encodes quality flags as a MySQL SET literal, for example {@code CLOCK_DRIFT,SEQUENCE_RESET}. */
    static String encodeFlags(Set<QualityFlag> flags) {
        return flags.stream().map(Enum::name).collect(Collectors.joining(","));
    }

    /** Decodes a MySQL SET value. Empty string means no flags. */
    static Set<QualityFlag> decodeFlags(String value) {
        EnumSet<QualityFlag> flags = EnumSet.noneOf(QualityFlag.class);
        if (value != null && !value.isEmpty()) {
            for (String name : value.split(",")) {
                flags.add(QualityFlag.valueOf(name));
            }
        }
        return flags;
    }

    /** Comma-separated {@code ?} placeholders for an IN list. */
    static String placeholders(int count) {
        return String.join(",", java.util.Collections.nCopies(count, "?"));
    }

    /**
     * Translation for read paths. A deadlock is not a retry signal outside a unit of work, so it becomes an unavailable
     * error with a short Retry-After instead of leaking {@link DeadlockRetry} to the core and REST.
     */
    static RuntimeException readFailure(SQLException e) {
        if (e.getErrorCode() == ER_LOCK_DEADLOCK) {
            return new TelemetryUnavailableException("database deadlock on read", DEADLOCK_RETRY_AFTER, e);
        }
        return unchecked(e);
    }

    /**
     * Translates a JDBC failure into the exception the core and REST expect. Deadlocks become {@link DeadlockRetry}
     * (the caller re-runs the unit of work); lock-wait timeouts, query timeouts and connection failures become
     * {@link TelemetryUnavailableException}; everything else is a {@link StoreException}. Never returns null.
     */
    static RuntimeException unchecked(SQLException e) {
        if (e.getErrorCode() == ER_LOCK_DEADLOCK) {
            return new DeadlockRetry(e);
        }
        if (e.getErrorCode() == ER_LOCK_WAIT_TIMEOUT) {
            return new TelemetryUnavailableException("charger is locked by another push, lock wait timed out",
                    RETRY_AFTER, e);
        }
        if (e.getErrorCode() == ER_QUERY_INTERRUPTED || e instanceof SQLTimeoutException) {
            return new TelemetryUnavailableException("database statement timed out", RETRY_AFTER, e);
        }
        if (isConnectionFailure(e)) {
            return new TelemetryUnavailableException("database unavailable", RETRY_AFTER, e);
        }
        return new StoreException("database operation failed: " + e.getMessage(), e);
    }

    private static boolean isConnectionFailure(SQLException e) {
        if (e instanceof SQLTransientConnectionException || e instanceof SQLNonTransientConnectionException) {
            return true;
        }
        String state = e.getSQLState();
        return state != null && state.startsWith("08");
    }
}
