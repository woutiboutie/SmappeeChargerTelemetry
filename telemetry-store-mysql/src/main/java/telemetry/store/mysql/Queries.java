package telemetry.store.mysql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import telemetry.api.IngestBatch;
import telemetry.api.Reading;
import telemetry.api.Revision;

/**
 * The SELECT statements over {@code sample_revision}, {@code ingest_batch} and {@code charger}. Each method runs on a
 * connection given by the caller, so the same code serves plain reads and reads inside a charger transaction.
 */
final class Queries {

    /**
     * Index entries read in the first round of the nearest-interval search. Usually the adjacent interval has energy,
     * so a small first round keeps the common case to a few rows.
     */
    static final int NEAREST_FIRST_PAGE = 4;

    /** Index entries read per further round when searching the nearest interval with energy (ADR 0005). */
    static final int NEAREST_PAGE = 32;

    private Queries() {
    }

    /** Current belief for each interval in {@code from..to} (both inclusive), optionally as of {@code asOf}. */
    static List<Reading> beliefSeries(Connection connection, String chargerId, Instant from, Instant to, Instant asOf)
            throws SQLException {
        if (from.isAfter(to)) {
            return List.of();
        }
        String condition = "r.charger_id = ? AND r.interval_start BETWEEN ? AND ?"
                + (asOf == null ? "" : " AND r.recorded_at <= ?");
        String sql = beliefSql(condition) + " ORDER BY b.interval_start";
        try (PreparedStatement statement = Sql.prepare(connection, sql)) {
            int index = 1;
            statement.setString(index++, chargerId);
            Sql.setUtc(statement, index++, from);
            Sql.setUtc(statement, index++, to);
            if (asOf != null) {
                Sql.setUtc(statement, index, asOf);
            }
            return readReadings(statement);
        }
    }

    /** Current belief for the given intervals (unordered; intervals without revisions are absent). */
    static Map<Instant, Reading> beliefsOf(Connection connection, String chargerId, Collection<Instant> intervals)
            throws SQLException {
        Map<Instant, Reading> beliefs = new HashMap<>();
        for (List<Instant> chunk : chunks(intervals)) {
            String sql = beliefSql("r.charger_id = ? AND r.interval_start IN (" + Sql.placeholders(chunk.size()) + ")");
            try (PreparedStatement statement = Sql.prepare(connection, sql)) {
                statement.setString(1, chargerId);
                for (int i = 0; i < chunk.size(); i++) {
                    Sql.setUtc(statement, i + 2, chunk.get(i));
                }
                for (Reading reading : readReadings(statement)) {
                    beliefs.put(reading.intervalStart(), reading);
                }
            }
        }
        return beliefs;
    }

    /** Every stored revision of the given intervals, of any sequence and batch. */
    static List<Revision> revisionsOf(Connection connection, String chargerId, Collection<Instant> intervals)
            throws SQLException {
        List<Revision> revisions = new ArrayList<>();
        for (List<Instant> chunk : chunks(intervals)) {
            String sql = "SELECT " + Rows.REVISION_COLUMNS + " FROM sample_revision"
                    + " WHERE charger_id = ? AND interval_start IN (" + Sql.placeholders(chunk.size()) + ")";
            try (PreparedStatement statement = Sql.prepare(connection, sql)) {
                statement.setString(1, chargerId);
                for (int i = 0; i < chunk.size(); i++) {
                    Sql.setUtc(statement, i + 2, chunk.get(i));
                }
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        revisions.add(Rows.revision(rs));
                    }
                }
            }
        }
        return revisions;
    }

    /** Belief for one interval as of {@code asOf}: greatest (recorded_at, source_seq) with recorded_at <= asOf. */
    static Optional<Reading> belief(Connection connection, String chargerId, Instant intervalStart, Instant asOf)
            throws SQLException {
        String sql = "SELECT " + Rows.READING_COLUMNS + " FROM sample_revision"
                + " WHERE charger_id = ? AND interval_start = ? AND recorded_at <= ?"
                + " ORDER BY recorded_at DESC, source_seq DESC LIMIT 1";
        try (PreparedStatement statement = Sql.prepare(connection, sql)) {
            statement.setString(1, chargerId);
            Sql.setUtc(statement, 2, intervalStart);
            Sql.setUtc(statement, 3, asOf);
            return readReadings(statement).stream().findFirst();
        }
    }

    /** The revision with the greatest (recorded_at, interval_start, source_seq) of the charger (ADR 0008). */
    static Optional<Revision> latest(Connection connection, String chargerId) throws SQLException {
        String sql = "SELECT " + Rows.REVISION_COLUMNS + " FROM sample_revision WHERE charger_id = ?"
                + " ORDER BY recorded_at DESC, interval_start DESC, source_seq DESC LIMIT 1";
        try (PreparedStatement statement = Sql.prepare(connection, sql)) {
            statement.setString(1, chargerId);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? Optional.of(Rows.revision(rs)) : Optional.empty();
            }
        }
    }

    static long countRevisions(Connection connection, String chargerId, Instant intervalStart) throws SQLException {
        String sql = "SELECT COUNT(*) FROM sample_revision WHERE charger_id = ? AND interval_start = ?";
        try (PreparedStatement statement = Sql.prepare(connection, sql)) {
            statement.setString(1, chargerId);
            Sql.setUtc(statement, 2, intervalStart);
            try (ResultSet rs = statement.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** The {@code limit} most recent revisions of one interval, returned oldest first. */
    static List<Revision> recentRevisions(Connection connection, String chargerId, Instant intervalStart, int limit)
            throws SQLException {
        String sql = "SELECT " + Rows.REVISION_COLUMNS + " FROM sample_revision"
                + " WHERE charger_id = ? AND interval_start = ?"
                + " ORDER BY recorded_at DESC, source_seq DESC LIMIT ?";
        List<Revision> newestFirst = new ArrayList<>();
        try (PreparedStatement statement = Sql.prepare(connection, sql)) {
            statement.setString(1, chargerId);
            Sql.setUtc(statement, 2, intervalStart);
            statement.setInt(3, limit);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    newestFirst.add(Rows.revision(rs));
                }
            }
        }
        Collections.reverse(newestFirst);
        return newestFirst;
    }

    /** The {@code limit} most recent batches of the charger, newest first. */
    static List<IngestBatch> recentBatches(Connection connection, String chargerId, int limit) throws SQLException {
        String sql = "SELECT " + Rows.BATCH_COLUMNS + " FROM ingest_batch WHERE charger_id = ?"
                + " ORDER BY received_at DESC, id DESC LIMIT ?";
        List<IngestBatch> batches = new ArrayList<>();
        try (PreparedStatement statement = Sql.prepare(connection, sql)) {
            statement.setString(1, chargerId);
            statement.setInt(2, limit);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    batches.add(Rows.batch(rs));
                }
            }
        }
        return batches;
    }

    /**
     * The nearest interval strictly before (or after) {@code cursor} whose current belief has energy. The search walks
     * the charger's intervals in pages ({@link #NEAREST_FIRST_PAGE}, then {@link #NEAREST_PAGE}), so it reads only as
     * far as it needs.
     */
    static Optional<Reading> nearestWithEnergy(Connection connection, String chargerId, Instant cursor, boolean earlier)
            throws SQLException {
        Instant position = cursor;
        int pageSize = NEAREST_FIRST_PAGE;
        while (true) {
            List<Instant> page = distinctIntervals(connection, chargerId, position, earlier, pageSize);
            pageSize = NEAREST_PAGE;
            if (page.isEmpty()) {
                return Optional.empty();
            }
            Map<Instant, Reading> beliefs = beliefsOf(connection, chargerId, page);
            for (Instant interval : page) {
                Reading reading = beliefs.get(interval);
                if (reading != null && reading.energyWh() != null) {
                    return Optional.of(reading);
                }
            }
            position = page.get(page.size() - 1);
        }
    }

    /**
     * Intervals with at least one revision, nearest first, strictly before or after {@code from}, taken from at most
     * {@code limit} index entries.
     *
     * <p>Deduplicated here rather than with {@code DISTINCT}: with {@code DISTINCT}, MySQL collects the charger's whole
     * history in a temporary table before applying the {@code LIMIT}, which makes every push O(history). The index hint
     * keeps the plan an ordered range scan on {@code ix_belief} even when the row estimates are stale (the optimizer
     * otherwise picks {@code ix_latest} and sorts the history). Revisions of one interval are adjacent in that order, so
     * the result can hold fewer than {@code limit} intervals; only an empty result means there is nothing further.
     */
    private static List<Instant> distinctIntervals(Connection connection, String chargerId, Instant from,
                                                   boolean earlier, int limit) throws SQLException {
        String sql = "SELECT interval_start FROM sample_revision FORCE INDEX (ix_belief)"
                + " WHERE charger_id = ? AND interval_start "
                + (earlier ? "< ? ORDER BY interval_start DESC" : "> ? ORDER BY interval_start ASC")
                + " LIMIT ?";
        Set<Instant> intervals = new LinkedHashSet<>();
        try (PreparedStatement statement = Sql.prepare(connection, sql)) {
            statement.setString(1, chargerId);
            Sql.setUtc(statement, 2, from);
            statement.setInt(3, limit);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    intervals.add(Sql.fromUtc(rs.getObject(1, LocalDateTime.class)));
                }
            }
        }
        return List.copyOf(intervals);
    }

    /** Window-function belief: the first row per interval in (recorded_at, source_seq) descending order. */
    private static String beliefSql(String condition) {
        return "SELECT " + Rows.READING_COLUMNS + " FROM ("
                + "SELECT r.*, ROW_NUMBER() OVER (PARTITION BY r.interval_start"
                + " ORDER BY r.recorded_at DESC, r.source_seq DESC) AS rn"
                + " FROM sample_revision r WHERE " + condition
                + ") b WHERE b.rn = 1";
    }

    private static List<Reading> readReadings(PreparedStatement statement) throws SQLException {
        List<Reading> readings = new ArrayList<>();
        try (ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                readings.add(Rows.reading(rs));
            }
        }
        return readings;
    }

    private static <T> List<List<T>> chunks(Collection<T> values) {
        List<T> all = List.copyOf(values);
        List<List<T>> chunks = new ArrayList<>();
        for (int start = 0; start < all.size(); start += Sql.IN_LIST_CHUNK) {
            chunks.add(all.subList(start, Math.min(all.size(), start + Sql.IN_LIST_CHUNK)));
        }
        return chunks;
    }
}
