package telemetry.core;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import telemetry.api.ChargerInfo;
import telemetry.api.ChargerPage;
import telemetry.api.IngestBatchList;
import telemetry.api.InvalidRequestException;
import telemetry.api.LatestReading;
import telemetry.api.Reading;
import telemetry.api.ReadingAt;
import telemetry.api.ReadingQueryService;
import telemetry.api.ReadingSeries;
import telemetry.api.Revision;
import telemetry.api.RevisionHistory;
import telemetry.api.UnknownChargerException;
import telemetry.spi.ChargerRegistry;
import telemetry.spi.SampleStore;

/**
 * Read side of the telemetry (ADR 0001, 0008, 0011, 0013). Composite responses read the data first, then the counts,
 * then the charger row, as the SPI requires (see {@link SampleStore}).
 */
@Component(service = ReadingQueryService.class)
public class ReadingQueryServiceImpl implements ReadingQueryService {

    @Reference
    private SampleStore store;

    @Reference
    private ChargerRegistry registry;

    private Clock clock = Clock.systemUTC();

    public ReadingQueryServiceImpl() {
        // required by Declarative Services
    }

    ReadingQueryServiceImpl(SampleStore store, ChargerRegistry registry, Clock clock) {
        this.store = store;
        this.registry = registry;
        this.clock = clock;
    }

    @Override
    public LatestReading latest(String chargerId) {
        QueryRules.chargerId(chargerId);
        Optional<Revision> latest = store.latestRevision(chargerId);
        Reading reading = null;
        int revisionCount = 0;
        if (latest.isPresent()) {
            Revision revision = latest.get();
            // as of the latest push: every revision of that push and of all earlier ones is visible
            reading = store.belief(chargerId, revision.intervalStart(), revision.recordedAt()).orElse(null);
            if (reading != null) {
                revisionCount = (int) store.countRevisions(chargerId, revision.intervalStart());
            }
        }
        ChargerInfo charger = charger(chargerId);
        Instant lastPushAt = charger.lastPushAt();
        if (reading != null && (lastPushAt == null || lastPushAt.isBefore(reading.recordedAt()))) {
            lastPushAt = reading.recordedAt();
        }
        return new LatestReading(chargerId, lastPushAt, reading, revisionCount);
    }

    @Override
    public ReadingAt reading(String chargerId, Instant intervalStart, Instant asOf) {
        QueryRules.chargerId(chargerId);
        QueryRules.aligned(intervalStart, "intervalStart");
        Instant effective = QueryRules.asOf(asOf, clock.instant());
        charger(chargerId);
        Reading reading = store.belief(chargerId, intervalStart, effective).orElse(null);
        return new ReadingAt(chargerId, effective, reading);
    }

    @Override
    public ReadingSeries readings(String chargerId, Instant from, Instant to, Instant asOf) {
        QueryRules.chargerId(chargerId);
        QueryRules.aligned(from, "from");
        QueryRules.aligned(to, "to");
        QueryRules.range(from, to);
        Instant effective = QueryRules.asOf(asOf, clock.instant());
        charger(chargerId);
        List<Reading> items = store.beliefSeries(chargerId, from, to, effective);
        return new ReadingSeries(chargerId, from, to, effective, items);
    }

    @Override
    public RevisionHistory history(String chargerId, Instant intervalStart, int limit) {
        QueryRules.chargerId(chargerId);
        QueryRules.aligned(intervalStart, "intervalStart");
        QueryRules.limit(limit);
        List<Revision> items = store.recentRevisions(chargerId, intervalStart, limit);
        long total = store.countRevisions(chargerId, intervalStart);
        charger(chargerId);
        // the count can only be ahead of the items, never behind (SPI read order)
        total = Math.max(total, items.size());
        return new RevisionHistory(chargerId, intervalStart, items, total, total > items.size());
    }

    @Override
    public ChargerInfo charger(String chargerId) {
        QueryRules.chargerId(chargerId);
        return registry.find(chargerId).orElseThrow(() -> new UnknownChargerException(chargerId));
    }

    @Override
    public ChargerPage chargers(int limit, String after) {
        QueryRules.limit(limit);
        if (after != null && after.isBlank()) {
            throw new InvalidRequestException("after must not be blank");
        }
        // one extra row tells whether a next page exists, so there is no empty last page
        List<ChargerInfo> rows = registry.list(after, limit + 1);
        if (rows.size() > limit) {
            List<ChargerInfo> items = List.copyOf(rows.subList(0, limit));
            return new ChargerPage(items, items.get(items.size() - 1).id());
        }
        return new ChargerPage(rows, null);
    }

    @Override
    public IngestBatchList ingestBatches(String chargerId, int limit) {
        QueryRules.chargerId(chargerId);
        QueryRules.limit(limit);
        charger(chargerId);
        return new IngestBatchList(chargerId, store.recentBatches(chargerId, limit));
    }
}
