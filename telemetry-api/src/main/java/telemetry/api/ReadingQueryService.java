package telemetry.api;

import java.time.Instant;

/**
 * Read side for charger metadata, belief queries and ingest history (ADR 0008, 0001, 0011).
 *
 * <p>Every method that takes a charger id throws {@link UnknownChargerException} when the charger has never
 * pushed. Interval arguments must be on a 5-minute boundary and {@code asOf} must not be in the future; both
 * violations throw {@link InvalidRequestException}. A {@code null} {@code asOf} means "now".
 *
 * <p>Composite responses ({@link #latest}, {@link #history}) are built from several store reads and are not one
 * snapshot. Implementations read the data before the counts and the charger row, so the response is still
 * consistent (see {@code SampleStore}). The record constructors do not re-check cross-field consistency for these.
 */
public interface ReadingQueryService {

    /** Latest reading: the newest interval of the most recent storing push (ADR 0008). */
    LatestReading latest(String chargerId);

    /** Belief for one interval as of {@code asOf} (ADR 0001). */
    ReadingAt reading(String chargerId, Instant intervalStart, Instant asOf);

    /**
     * Belief series for labels {@code from..to} inclusive, as of {@code asOf}. The range is at most 31 days.
     */
    ReadingSeries readings(String chargerId, Instant from, Instant to, Instant asOf);

    /**
     * Revisions of one interval, most recent {@code limit} presented oldest first (ADR 0011). {@code limit}
     * is between 1 and 1000.
     */
    RevisionHistory history(String chargerId, Instant intervalStart, int limit);

    /** One charger by id. */
    ChargerInfo charger(String chargerId);

    /**
     * Chargers ordered by id, keyset-paginated. {@code after} is the last id of the previous page, or
     * {@code null} for the first page. {@code limit} is between 1 and 1000.
     */
    ChargerPage chargers(int limit, String after);

    /** Recent committed batches, newest first. {@code limit} is between 1 and 1000. */
    IngestBatchList ingestBatches(String chargerId, int limit);
}
