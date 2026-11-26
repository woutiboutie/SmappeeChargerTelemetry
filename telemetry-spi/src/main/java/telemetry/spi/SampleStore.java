package telemetry.spi;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import telemetry.api.IngestBatch;
import telemetry.api.Reading;
import telemetry.api.Revision;

/**
 * Persistence of revisions, ingest batches and belief. Implemented by the storage bundle (ADR 0009).
 *
 * <p>Conventions for all read methods: intervals are UTC and aligned to 5 minutes; an unknown charger gives an empty
 * result (the core checks the {@link ChargerRegistry} for 404s); {@code asOf} is an instant, and only revisions with
 * {@code recordedAt <= asOf} are considered (ADR 0001). Methods throw
 * {@link telemetry.api.TelemetryUnavailableException} when the database cannot be reached.
 *
 * <p><b>Composite responses are not snapshot-consistent across calls.</b> Each method runs in its own read. A
 * response that combines several calls (latest reading, history) must therefore call them in this order, which
 * makes the combination monotone because the store is append-only (ADR 0001):
 * <ol>
 *   <li>the data first: {@link #latestRevision} or {@link #recentRevisions},</li>
 *   <li>then the counts: {@link #countRevisions},</li>
 *   <li>then the charger row last: {@link ChargerRegistry#find} for {@code lastPushAt}.</li>
 * </ol>
 * With this order {@code lastPushAt >= reading.recordedAt} and {@code totalRevisions >= items.size()} hold, and core
 * still clamps defensively (for example {@code max(total, items.size())}) before building the api records.
 */
public interface SampleStore {

    /**
     * Runs {@code work} inside one database transaction for one charger (ADR 0010):
     * <ol>
     *   <li>registers the charger if it is new (without a rating),</li>
     *   <li>takes the per-charger row lock, waiting at most 5 seconds,</li>
     *   <li>stamps {@code recordedAt} from the database clock, never before the previous batch of the charger,</li>
     *   <li>calls {@code work} with a handle to that locked state,</li>
     *   <li>commits when {@code work} returns, or rolls back when it throws.</li>
     * </ol>
     * A deadlock (1213) re-runs {@code work} from the start, up to three attempts in total. A lock-wait timeout is
     * not retried; it is thrown as {@link telemetry.api.TelemetryUnavailableException} with a retry-after hint, so
     * the charger retries the whole push later.
     *
     * @param chargerId the charger; case-sensitive
     * @param work the unit of work, which must be re-runnable (see {@link ChargerUnitOfWork})
     * @return the value returned by the successful attempt
     * @throws telemetry.api.TelemetryUnavailableException lock-wait timeout or database unavailable
     */
    <T> T inChargerTransaction(String chargerId, ChargerUnitOfWork<T> work);

    /**
     * The revision of the latest storing push: greatest {@code (recordedAt, intervalStart, sourceSequence)} over all
     * revisions of the charger (ADR 0008). Empty if the charger has no revisions. A duplicate-only push does not
     * count, because it stores nothing.
     */
    Optional<Revision> latestRevision(String chargerId);

    /**
     * Number of stored revisions for one interval, of any {@code recordedAt}. Used for {@code revisionCount} and
     * for the {@code totalRevisions} of a history. Zero for unknown intervals.
     */
    long countRevisions(String chargerId, Instant intervalStart);

    /**
     * Belief for one interval as of {@code asOf}: the row with the greatest {@code (recordedAt, sourceSequence)}
     * among rows with {@code recordedAt <= asOf} (ADR 0001, 0003). Empty if no such row exists. The returned
     * reading may have null energy or temperature.
     */
    Optional<Reading> belief(String chargerId, Instant intervalStart, Instant asOf);

    /**
     * Belief for every interval in {@code from..to}, both inclusive, as of {@code asOf}. Ordered by
     * {@code intervalStart} ascending. One reading per interval that has a revision with {@code recordedAt <= asOf}.
     * Intervals whose belief has no energy are included; callers filter. Empty if {@code from} is after {@code to}.
     */
    List<Reading> beliefSeries(String chargerId, Instant from, Instant to, Instant asOf);

    /**
     * The {@code limit} most recent revisions of one interval (greatest {@code recordedAt}, then
     * {@code sourceSequence}), returned oldest first (ADR 0011). {@code limit} is at least 1.
     */
    List<Revision> recentRevisions(String chargerId, Instant intervalStart, int limit);

    /**
     * The {@code limit} most recent committed batches of the charger, newest first (ADR 0002). Includes batches
     * that stored nothing but duplicates.
     */
    List<IngestBatch> recentBatches(String chargerId, int limit);
}
