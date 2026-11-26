package telemetry.store.mysql;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import telemetry.api.IngestBatch;
import telemetry.api.Reading;
import telemetry.api.Revision;
import telemetry.api.TelemetryUnavailableException;
import telemetry.spi.ChargerUnitOfWork;
import telemetry.spi.SampleStore;

/**
 * JDBC implementation of {@link SampleStore} (ADR 0001, 0010).
 *
 * <p>{@link #inChargerTransaction} runs one short transaction per attempt: READ COMMITTED with autocommit off, the
 * charger row registered and locked, {@code recorded_at} stamped from the database clock, then the unit of work,
 * then commit. A deadlock re-runs the whole unit of work, up to {@link Sql#MAX_ATTEMPTS} attempts. A lock-wait timeout
 * is never retried. Reads run on their own pooled connection, one statement each.
 */
@Component(service = SampleStore.class)
public class JdbcSampleStore implements SampleStore {

    @Reference(target = "(dataSourceName=telemetry)")
    private DataSource dataSource;

    @Override
    public <T> T inChargerTransaction(String chargerId, ChargerUnitOfWork<T> work) {
        Objects.requireNonNull(chargerId, "chargerId");
        Objects.requireNonNull(work, "work");
        for (int attempt = 1; ; attempt++) {
            try {
                return attempt(chargerId, work);
            } catch (DeadlockRetry deadlock) {
                if (attempt >= Sql.MAX_ATTEMPTS) {
                    throw new TelemetryUnavailableException("deadlock persisted after " + attempt + " attempts",
                            Sql.DEADLOCK_RETRY_AFTER, deadlock);
                }
            }
        }
    }

    @Override
    public Optional<Revision> latestRevision(String chargerId) {
        return Sql.read(dataSource, c -> Queries.latest(c, chargerId));
    }

    @Override
    public long countRevisions(String chargerId, Instant intervalStart) {
        return Sql.read(dataSource, c -> Queries.countRevisions(c, chargerId, intervalStart));
    }

    @Override
    public Optional<Reading> belief(String chargerId, Instant intervalStart, Instant asOf) {
        return Sql.read(dataSource, c -> Queries.belief(c, chargerId, intervalStart, asOf));
    }

    @Override
    public List<Reading> beliefSeries(String chargerId, Instant from, Instant to, Instant asOf) {
        return Sql.read(dataSource, c -> Queries.beliefSeries(c, chargerId, from, to, asOf));
    }

    @Override
    public List<Revision> recentRevisions(String chargerId, Instant intervalStart, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1: " + limit);
        }
        return Sql.read(dataSource, c -> Queries.recentRevisions(c, chargerId, intervalStart, limit));
    }

    @Override
    public List<IngestBatch> recentBatches(String chargerId, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1: " + limit);
        }
        return Sql.read(dataSource, c -> Queries.recentBatches(c, chargerId, limit));
    }

    /** One attempt: a fresh connection, transaction, lock and unit of work. Returns the work result after commit. */
    private <T> T attempt(String chargerId, ChargerUnitOfWork<T> work) {
        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            int previousIsolation = connection.getTransactionIsolation();
            try {
                connection.setAutoCommit(false);
                connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
                var snapshot = JdbcChargerTransaction.lockCharger(connection, chargerId);
                T result = work.execute(new JdbcChargerTransaction(connection, chargerId, snapshot));
                connection.commit();
                return result;
            } catch (SQLException e) {
                rollbackQuietly(connection);
                throw Sql.unchecked(e);
            } catch (RuntimeException | Error e) {
                rollbackQuietly(connection);
                throw e;
            } finally {
                restoreQuietly(connection, previousAutoCommit, previousIsolation);
            }
        } catch (SQLException e) {
            throw Sql.unchecked(e);
        }
    }

    private static void rollbackQuietly(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // The connection is broken; the pool discards it. The original failure is the one that matters.
        }
    }

    private static void restoreQuietly(Connection connection, boolean autoCommit, int isolation) {
        try {
            connection.setTransactionIsolation(isolation);
            connection.setAutoCommit(autoCommit);
        } catch (SQLException ignored) {
            // Same as above: a connection that cannot be restored is not returned to a healthy pool state anyway.
        }
    }
}
