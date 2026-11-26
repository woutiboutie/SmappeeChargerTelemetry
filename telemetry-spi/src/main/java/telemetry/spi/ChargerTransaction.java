package telemetry.spi;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import telemetry.api.IngestCounts;
import telemetry.api.Reading;
import telemetry.api.Revision;

/**
 * Handle to one charger's locked transaction. Obtained only inside {@link ChargerUnitOfWork#execute}.
 *
 * <p>All reads see every row committed before the charger lock was acquired (READ COMMITTED, ADR 0010), and rows
 * written earlier in this same transaction. "Current belief" below means the belief over those rows: the revision
 * with the greatest {@code (recordedAt, sourceSequence)} per interval (ADR 0001, 0003). Rows of this batch are not
 * visible to the read methods until {@link #insertRevisions} has been called.
 *
 * <p>Method order expected by the ingest flow (architecture section 3): {@link #snapshot()}, the read methods,
 * then {@link #insertBatch}, {@link #insertRevisions} and {@link #updateCharger}.
 */
public interface ChargerTransaction {

    /**
     * The locked charger row and the transaction time for this batch. The charger is registered by the store on its
     * first push, so the snapshot always exists; on a first push its optional fields are null.
     */
    ChargerSnapshot snapshot();

    /**
     * Every stored revision whose {@code intervalStart} is one of the given values, of any sequence and in any
     * batch, not only the belief. Used to build the identity-key set for classification (ADR 0002) and to compare
     * content for {@code CONFLICT}. Order unspecified. Empty input gives an empty list.
     */
    List<Revision> revisionsInIntervals(Collection<Instant> intervalStarts);

    /**
     * Current belief for every interval in {@code from..to}, both inclusive, that has at least one stored revision.
     * Ordered by {@code intervalStart} ascending. Intervals whose belief has a null energy are included; callers
     * filter. Returns an empty list if {@code from} is after {@code to}.
     */
    List<Reading> beliefBetween(Instant from, Instant to);

    /**
     * The nearest interval strictly before {@code before} whose current belief has a non-null {@code energyWh},
     * searched without a lower bound (ADR 0005: "neighbours are found by belief"). Empty if none exists.
     */
    Optional<Reading> nearestEarlierWithEnergy(Instant before);

    /**
     * The nearest interval strictly after {@code after} whose current belief has a non-null {@code energyWh},
     * searched without an upper bound. Empty if none exists.
     */
    Optional<Reading> nearestLaterWithEnergy(Instant after);

    /**
     * Inserts the {@code ingest_batch} row with {@code receivedAt = snapshot().recordedAt()} and returns its
     * generated id. Must be called before {@link #insertRevisions}, because revisions reference the batch.
     * Calling it twice in one attempt is an error.
     */
    long insertBatch(IngestCounts counts);

    /**
     * Inserts revisions in one batch statement. Each revision's {@code batchId} must be the id returned by
     * {@link #insertBatch} in this attempt, and its {@code recordedAt} must equal {@code snapshot().recordedAt()}.
     * An empty list is a no-op. A unique-key violation is an error: the classifier must have prevented it (ADR 0002).
     */
    void insertRevisions(List<Revision> revisions);

    /**
     * Updates the charger row: rating, rating change timestamp, firmware, highest sequence (null components are left
     * unchanged, see {@link ChargerUpdate}) and always {@code last_push_at = snapshot().recordedAt()}.
     */
    void updateCharger(ChargerUpdate update);
}
