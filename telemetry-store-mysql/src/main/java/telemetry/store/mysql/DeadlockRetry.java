package telemetry.store.mysql;

import java.sql.SQLException;

/**
 * Internal signal: the database rolled the transaction back because of a deadlock (error 1213). The store re-runs
 * the whole unit of work (ADR 0010). It never escapes {@link JdbcSampleStore#inChargerTransaction}.
 */
final class DeadlockRetry extends RuntimeException {

    private static final long serialVersionUID = 1L;

    DeadlockRetry(SQLException cause) {
        super("deadlock detected", cause);
    }
}
