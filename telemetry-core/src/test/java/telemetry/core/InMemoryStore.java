package telemetry.core;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import telemetry.api.ChargerInfo;
import telemetry.api.IngestBatch;
import telemetry.api.IngestCounts;
import telemetry.api.Reading;
import telemetry.api.Revision;
import telemetry.spi.ChargerRegistry;
import telemetry.spi.ChargerSnapshot;
import telemetry.spi.ChargerTransaction;
import telemetry.spi.ChargerUnitOfWork;
import telemetry.spi.ChargerUpdate;
import telemetry.spi.SampleStore;

/**
 * In-memory SampleStore and ChargerRegistry honouring the SPI semantics: a unit of work sees committed rows and its own
 * writes, commits on return and discards everything on an exception. {@link #rerunEachTransaction} runs every unit
 * of work twice (first attempt discarded), like a deadlock retry, to test re-runnability.
 */
final class InMemoryStore implements SampleStore, ChargerRegistry {

    private static final class ChargerRow {
        final String id;
        Integer ratedW;
        Instant ratedChangedAt;
        String firmware;
        Long maxSeq;
        Instant maxSeqInterval;
        Instant lastPushAt;

        ChargerRow(String id) {
            this.id = id;
        }

        ChargerRow copy() {
            ChargerRow c = new ChargerRow(id);
            c.ratedW = ratedW;
            c.ratedChangedAt = ratedChangedAt;
            c.firmware = firmware;
            c.maxSeq = maxSeq;
            c.maxSeqInterval = maxSeqInterval;
            c.lastPushAt = lastPushAt;
            return c;
        }
    }

    private record StoredBatch(String chargerId, IngestBatch batch) {
    }

    private final Supplier<Instant> databaseClock;
    private final Map<String, ChargerRow> chargers = new TreeMap<>();
    private final List<Revision> revisions = new ArrayList<>();
    private final List<StoredBatch> batches = new ArrayList<>();
    private long nextBatchId = 1;
    boolean rerunEachTransaction;
    int transactions;

    InMemoryStore(Supplier<Instant> databaseClock) {
        this.databaseClock = databaseClock;
    }

    @Override
    public <T> T inChargerTransaction(String chargerId, ChargerUnitOfWork<T> work) {
        if (rerunEachTransaction) {
            // a deadlock retry: the first attempt is rolled back, nothing of it is committed
            work.execute(new Tx(chargerId));
        }
        Tx tx = new Tx(chargerId);
        T result = work.execute(tx);
        tx.commit();
        transactions++;
        return result;
    }


    @Override
    public Optional<Revision> latestRevision(String chargerId) {
        return revisions.stream().filter(r -> r.chargerId().equals(chargerId))
                .max(Comparator.comparing(Revision::recordedAt)
                        .thenComparing(Revision::intervalStart)
                        .thenComparing(r -> r.sample().sequence()));
    }

    @Override
    public long countRevisions(String chargerId, Instant intervalStart) {
        return revisions.stream().filter(r -> r.chargerId().equals(chargerId)
                && r.intervalStart().equals(intervalStart)).count();
    }

    @Override
    public Optional<Reading> belief(String chargerId, Instant intervalStart, Instant asOf) {
        return beliefOf(revisions, chargerId, intervalStart, asOf);
    }

    @Override
    public List<Reading> beliefSeries(String chargerId, Instant from, Instant to, Instant asOf) {
        return beliefsBetween(revisions, chargerId, from, to, asOf);
    }

    @Override
    public List<Revision> recentRevisions(String chargerId, Instant intervalStart, int limit) {
        List<Revision> matching = revisions.stream()
                .filter(r -> r.chargerId().equals(chargerId) && r.intervalStart().equals(intervalStart))
                .sorted(Comparator.comparing(Revision::recordedAt).thenComparing(r -> r.sample().sequence()))
                .toList();
        return matching.subList(Math.max(0, matching.size() - limit), matching.size());
    }

    @Override
    public List<IngestBatch> recentBatches(String chargerId, int limit) {
        return batches.stream().filter(b -> b.chargerId().equals(chargerId)).map(StoredBatch::batch)
                .sorted(Comparator.comparingLong(IngestBatch::batchId).reversed())
                .limit(limit).toList();
    }

    @Override
    public Optional<ChargerInfo> find(String chargerId) {
        ChargerRow row = chargers.get(chargerId);
        return row == null ? Optional.empty()
                : Optional.of(new ChargerInfo(row.id, row.ratedW, row.ratedChangedAt, row.firmware, row.lastPushAt));
    }

    @Override
    public List<ChargerInfo> list(String afterId, int limit) {
        return chargers.keySet().stream()
                .filter(id -> afterId == null || id.compareTo(afterId) > 0)
                .limit(limit)
                .map(id -> find(id).orElseThrow())
                .toList();
    }

    /** All revisions of the charger, for assertions. */
    List<Revision> allRevisions(String chargerId) {
        return revisions.stream().filter(r -> r.chargerId().equals(chargerId)).toList();
    }

    /** Highest sequence the charger has sent so far (bookkeeping of ADR 0002), for assertions. */
    Long maxSourceSeq(String chargerId) {
        return chargers.get(chargerId).maxSeq;
    }

    /** Interval the highest sequence was emitted for, for assertions. */
    Instant maxSeqInterval(String chargerId) {
        return chargers.get(chargerId).maxSeqInterval;
    }

    List<IngestBatch> allBatches(String chargerId) {
        return batches.stream().filter(b -> b.chargerId().equals(chargerId)).map(StoredBatch::batch).toList();
    }

    private static Optional<Reading> beliefOf(List<Revision> all, String chargerId, Instant interval, Instant asOf) {
        return all.stream()
                .filter(r -> r.chargerId().equals(chargerId) && r.intervalStart().equals(interval))
                .filter(r -> !r.recordedAt().isAfter(asOf))
                .max(Comparator.comparing(Revision::recordedAt).thenComparingLong(r -> r.sample().sequence()))
                .map(InMemoryStore::toReading);
    }

    private static List<Reading> beliefsBetween(List<Revision> all, String chargerId, Instant from, Instant to,
                                                Instant asOf) {
        Set<Instant> intervals = new HashSet<>();
        for (Revision r : all) {
            if (r.chargerId().equals(chargerId) && !r.intervalStart().isBefore(from)
                    && !r.intervalStart().isAfter(to) && !r.recordedAt().isAfter(asOf)) {
                intervals.add(r.intervalStart());
            }
        }
        return intervals.stream().sorted().map(i -> beliefOf(all, chargerId, i, asOf).orElseThrow()).toList();
    }

    private static Reading toReading(Revision r) {
        return new Reading(r.intervalStart(), r.sample().energyWh(), r.sample().temperatureC(), r.ratedPowerW(),
                r.sample().sequence(), r.recordedAt(), r.flags());
    }

    /** One locked transaction on a copy of the state; commit applies the staged writes. */
    private final class Tx implements ChargerTransaction {
        private final String chargerId;
        private final ChargerRow row;
        private final boolean registeredNow;
        private final Instant recordedAt;
        private final List<Revision> staged = new ArrayList<>();
        private final List<StoredBatch> stagedBatches = new ArrayList<>();
        private Long batchId;
        private ChargerUpdate update;

        Tx(String chargerId) {
            this.chargerId = chargerId;
            ChargerRow existing = chargers.get(chargerId);
            this.registeredNow = existing == null;
            this.row = existing == null ? new ChargerRow(chargerId) : existing.copy();
            Instant now = databaseClock.get();
            this.recordedAt = row.lastPushAt == null || !now.isBefore(row.lastPushAt.plusNanos(1000))
                    ? now : row.lastPushAt.plusNanos(1000);
        }

        @Override
        public ChargerSnapshot snapshot() {
            return new ChargerSnapshot(chargerId, row.ratedW, row.ratedChangedAt, row.firmware, row.maxSeq,
                    row.maxSeqInterval, row.lastPushAt, recordedAt);
        }

        private List<Revision> visible() {
            List<Revision> all = new ArrayList<>(revisions);
            all.addAll(staged);
            return all;
        }

        @Override
        public List<Revision> revisionsInIntervals(Collection<Instant> intervalStarts) {
            Set<Instant> wanted = new HashSet<>(intervalStarts);
            return visible().stream().filter(r -> r.chargerId().equals(chargerId) && wanted.contains(r.intervalStart()))
                    .toList();
        }

        @Override
        public List<Reading> beliefBetween(Instant from, Instant to) {
            return beliefsBetween(visible(), chargerId, from, to, Instant.MAX);
        }

        @Override
        public Optional<Reading> nearestEarlierWithEnergy(Instant before) {
            return allBeliefs().stream().filter(r -> r.intervalStart().isBefore(before) && r.energyWh() != null)
                    .max(Comparator.comparing(Reading::intervalStart));
        }

        @Override
        public Optional<Reading> nearestLaterWithEnergy(Instant after) {
            return allBeliefs().stream().filter(r -> r.intervalStart().isAfter(after) && r.energyWh() != null)
                    .min(Comparator.comparing(Reading::intervalStart));
        }

        private List<Reading> allBeliefs() {
            Set<Instant> intervals = new HashSet<>();
            for (Revision r : visible()) {
                if (r.chargerId().equals(chargerId)) {
                    intervals.add(r.intervalStart());
                }
            }
            Map<Instant, Reading> result = new HashMap<>();
            for (Instant interval : intervals) {
                beliefOf(visible(), chargerId, interval, Instant.MAX).ifPresent(r -> result.put(interval, r));
            }
            return new ArrayList<>(result.values());
        }

        @Override
        public long insertBatch(IngestCounts counts) {
            if (batchId != null) {
                throw new IllegalStateException("batch already inserted in this attempt");
            }
            batchId = nextBatchId++;
            stagedBatches.add(new StoredBatch(chargerId, new IngestBatch(batchId, recordedAt, counts)));
            return batchId;
        }

        @Override
        public void insertRevisions(List<Revision> revisions) {
            Set<String> keys = new HashSet<>();
            for (Revision r : visible()) {
                keys.add(r.chargerId() + "|" + r.intervalStart() + "|" + r.sample().sequence());
            }
            for (Revision r : revisions) {
                if (batchId == null || r.batchId() != batchId || !r.recordedAt().equals(recordedAt)) {
                    throw new IllegalStateException("revision does not belong to this batch");
                }
                String key = r.chargerId() + "|" + r.intervalStart() + "|" + r.sample().sequence();
                if (!keys.add(key)) {
                    throw new IllegalStateException("unique key violation: " + key);
                }
                staged.add(r);
            }
        }

        @Override
        public void updateCharger(ChargerUpdate update) {
            this.update = update;
        }

        void commit() {
            if (update != null) {
                if (update.ratedPowerW() != null) {
                    row.ratedW = update.ratedPowerW();
                }
                if (update.ratedPowerChangedAt() != null) {
                    row.ratedChangedAt = update.ratedPowerChangedAt();
                }
                if (update.firmwareVersion() != null) {
                    row.firmware = update.firmwareVersion();
                }
                if (update.maxSourceSeq() != null) {
                    row.maxSeq = update.maxSourceSeq();
                    row.maxSeqInterval = update.maxSeqInterval();
                }
            }
            row.lastPushAt = recordedAt;
            chargers.put(chargerId, row);
            revisions.addAll(staged);
            batches.addAll(stagedBatches);
        }
    }
}
