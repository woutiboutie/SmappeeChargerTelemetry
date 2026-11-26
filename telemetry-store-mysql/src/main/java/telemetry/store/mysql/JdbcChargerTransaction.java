package telemetry.store.mysql;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import telemetry.api.IngestCounts;
import telemetry.api.Reading;
import telemetry.api.Revision;
import telemetry.spi.ChargerSnapshot;
import telemetry.spi.ChargerTransaction;
import telemetry.spi.ChargerUpdate;

/**
 * The {@link ChargerTransaction} handle over one open transaction of one connection (ADR 0010). Each method maps to
 * one or a few statements on that connection; SQL failures are translated with {@link Sql#unchecked}.
 */
final class JdbcChargerTransaction implements ChargerTransaction {

    private static final String INSERT_REVISION = "INSERT INTO sample_revision (charger_id, interval_start, source_seq,"
            + " energy_wh, temperature_c, rated_power_w, reported_at, recorded_at, batch_id, quality_flags)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String UPDATE_CHARGER = "UPDATE charger SET"
            + " rated_power_w = COALESCE(?, rated_power_w),"
            + " rated_power_changed_at = COALESCE(?, rated_power_changed_at),"
            + " firmware_version = COALESCE(?, firmware_version),"
            + " max_source_seq = COALESCE(?, max_source_seq),"
            + " max_seq_interval = COALESCE(?, max_seq_interval),"
            + " last_push_at = ?"
            + " WHERE id = ?";

    private final Connection connection;
    private final String chargerId;
    private final ChargerSnapshot snapshot;
    private Long batchId;

    JdbcChargerTransaction(Connection connection, String chargerId, ChargerSnapshot snapshot) {
        this.connection = connection;
        this.chargerId = chargerId;
        this.snapshot = snapshot;
    }

    /**
     * Registers the charger if it is new, takes the per-charger row lock and stamps the batch's {@code recordedAt} from
     * the database clock (ADR 0006, 0010). Runs on the transaction's connection.
     */
    static ChargerSnapshot lockCharger(Connection connection, String chargerId) throws SQLException {
        try (PreparedStatement register = Sql.prepare(connection,
                "INSERT INTO charger (id, created_at) VALUES (?, UTC_TIMESTAMP(6)) ON DUPLICATE KEY UPDATE id = id")) {
            register.setString(1, chargerId);
            register.executeUpdate();
        }
        String lockSql = "SELECT rated_power_w, rated_power_changed_at, firmware_version, max_source_seq,"
                + " max_seq_interval, last_push_at,"
                + " GREATEST(UTC_TIMESTAMP(6), COALESCE(last_push_at + INTERVAL 1 MICROSECOND, UTC_TIMESTAMP(6)))"
                + " AS recorded_at"
                + " FROM charger WHERE id = ? FOR UPDATE";
        try (PreparedStatement lock = Sql.prepare(connection, lockSql)) {
            lock.setString(1, chargerId);
            try (ResultSet rs = lock.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("charger row missing after registration: " + chargerId);
                }
                return Rows.snapshot(rs, chargerId);
            }
        }
    }

    @Override
    public ChargerSnapshot snapshot() {
        return snapshot;
    }

    @Override
    public List<Revision> revisionsInIntervals(Collection<Instant> intervalStarts) {
        return run(c -> Queries.revisionsOf(c, chargerId, intervalStarts));
    }

    @Override
    public List<Reading> beliefBetween(Instant from, Instant to) {
        return run(c -> Queries.beliefSeries(c, chargerId, from, to, null));
    }

    @Override
    public Optional<Reading> nearestEarlierWithEnergy(Instant before) {
        return run(c -> Queries.nearestWithEnergy(c, chargerId, before, true));
    }

    @Override
    public Optional<Reading> nearestLaterWithEnergy(Instant after) {
        return run(c -> Queries.nearestWithEnergy(c, chargerId, after, false));
    }

    @Override
    public long insertBatch(IngestCounts counts) {
        if (batchId != null) {
            throw new IllegalStateException("insertBatch was already called in this attempt");
        }
        return run(c -> {
            String sql = "INSERT INTO ingest_batch (charger_id, received_at, sample_count, created_count,"
                    + " duplicate_count, conflict_count, flagged_count) VALUES (?, ?, ?, ?, ?, ?, ?)";
            try (PreparedStatement statement = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                statement.setQueryTimeout(Sql.QUERY_TIMEOUT_SECONDS);
                statement.setString(1, chargerId);
                Sql.setUtc(statement, 2, snapshot.recordedAt());
                statement.setInt(3, counts.sampleCount());
                statement.setInt(4, counts.created());
                statement.setInt(5, counts.duplicate());
                statement.setInt(6, counts.conflict());
                statement.setInt(7, counts.flagged());
                statement.executeUpdate();
                try (ResultSet keys = statement.getGeneratedKeys()) {
                    if (!keys.next()) {
                        throw new IllegalStateException("ingest_batch insert returned no generated key");
                    }
                    long id = keys.getLong(1);
                    batchId = id;
                    return id;
                }
            }
        });
    }

    @Override
    public void insertRevisions(List<Revision> revisions) {
        if (revisions.isEmpty()) {
            return;
        }
        if (batchId == null) {
            throw new IllegalStateException("insertBatch must be called before insertRevisions");
        }
        for (Revision revision : revisions) {
            if (revision.batchId() != batchId) {
                throw new IllegalArgumentException("revision belongs to batch " + revision.batchId()
                        + " but this transaction inserted batch " + batchId);
            }
            if (!revision.recordedAt().equals(snapshot.recordedAt())) {
                throw new IllegalArgumentException("revision recordedAt must equal the batch transaction time");
            }
        }
        run(c -> {
            try (PreparedStatement statement = Sql.prepare(c, INSERT_REVISION)) {
                for (Revision revision : revisions) {
                    bindRevision(statement, revision);
                    statement.addBatch();
                }
                statement.executeBatch();
            }
            return null;
        });
    }

    @Override
    public void updateCharger(ChargerUpdate update) {
        run(c -> {
            try (PreparedStatement statement = Sql.prepare(c, UPDATE_CHARGER)) {
                if (update.ratedPowerW() == null) {
                    statement.setNull(1, Types.INTEGER);
                } else {
                    statement.setInt(1, update.ratedPowerW());
                }
                Sql.setUtc(statement, 2, update.ratedPowerChangedAt());
                statement.setString(3, update.firmwareVersion());
                if (update.maxSourceSeq() == null) {
                    statement.setNull(4, Types.BIGINT);
                } else {
                    statement.setLong(4, update.maxSourceSeq());
                }
                Sql.setUtc(statement, 5, update.maxSeqInterval());
                Sql.setUtc(statement, 6, snapshot.recordedAt());
                statement.setString(7, chargerId);
                if (statement.executeUpdate() != 1) {
                    throw new IllegalStateException("charger row not updated: " + chargerId);
                }
            }
            return null;
        });
    }

    private void bindRevision(PreparedStatement statement, Revision revision) throws SQLException {
        statement.setString(1, chargerId);
        Sql.setUtc(statement, 2, revision.intervalStart());
        statement.setLong(3, revision.sample().sequence());
        if (revision.sample().energyWh() == null) {
            statement.setNull(4, Types.BIGINT);
        } else {
            statement.setLong(4, revision.sample().energyWh());
        }
        BigDecimal temperature = revision.sample().temperatureC();
        if (temperature == null) {
            statement.setNull(5, Types.DECIMAL);
        } else {
            statement.setBigDecimal(5, temperature);
        }
        if (revision.ratedPowerW() == null) {
            statement.setNull(6, Types.INTEGER);
        } else {
            statement.setInt(6, revision.ratedPowerW());
        }
        // DATETIME(3) holds milliseconds; the raw charger timestamp is kept at that precision.
        Sql.setUtc(statement, 7, revision.sample().reportedAt().truncatedTo(ChronoUnit.MILLIS));
        Sql.setUtc(statement, 8, revision.recordedAt());
        statement.setLong(9, batchId);
        statement.setString(10, Sql.encodeFlags(revision.flags()));
    }

    /** Runs one statement group on the transaction connection, translating SQL failures. */
    private <T> T run(Sql.SqlFunction<Connection, T> work) {
        try {
            return work.apply(connection);
        } catch (SQLException e) {
            throw Sql.unchecked(e);
        }
    }
}
