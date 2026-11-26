package telemetry.core;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.metatype.annotations.Designate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import telemetry.api.BatchTooLargeException;
import telemetry.api.ChargerMetadata;
import telemetry.api.IngestCounts;
import telemetry.api.IngestRequest;
import telemetry.api.IngestResult;
import telemetry.api.IngestService;
import telemetry.api.InvalidRequestException;
import telemetry.api.InvalidSamplesException;
import telemetry.api.QualityFlag;
import telemetry.api.Reading;
import telemetry.api.Revision;
import telemetry.api.Sample;
import telemetry.core.RatedPowerResolver.RatingDecision;
import telemetry.core.SampleValidator.ValidationResult;
import telemetry.api.SampleOutcome;
import telemetry.api.SampleResult;
import telemetry.spi.ChargerSnapshot;
import telemetry.spi.ChargerTransaction;
import telemetry.spi.ChargerUpdate;
import telemetry.spi.SampleStore;

/**
 * Ingest of one push (ADR 0002, 0004, 0005, 0013): validate, classify and store the batch atomically per charger.
 */
@Designate(ocd = ValidationConfig.class)
@Component(service = IngestService.class, configurationPid = "telemetry.validation",
        configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class IngestServiceImpl implements IngestService {

    private static final Logger LOG = LoggerFactory.getLogger(IngestServiceImpl.class);

    @Reference
    private SampleStore store;

    private Clock clock = Clock.systemUTC();
    private volatile ValidationSettings settings = ValidationSettings.defaults();

    public IngestServiceImpl() {
        // required by Declarative Services
    }

    IngestServiceImpl(SampleStore store, Clock clock, ValidationSettings settings) {
        this.store = store;
        this.clock = clock;
        this.settings = settings;
    }

    @Activate
    void activate(ValidationConfig config) {
        apply(config);
    }

    @Modified
    void modified(ValidationConfig config) {
        apply(config);
    }

    private void apply(ValidationConfig config) {
        try {
            settings = new ValidationSettings(
                    Duration.ofSeconds(config.futureToleranceSeconds()),
                    Duration.parse(config.maxSampleAge()),
                    Duration.ofSeconds(config.driftFlagSeconds()),
                    BigDecimal.valueOf(config.temperatureMinC()),
                    BigDecimal.valueOf(config.temperatureMaxC()),
                    config.ratedPowerMinW(),
                    config.ratedPowerMaxW(),
                    config.maxBatchSize());
        } catch (RuntimeException e) {
            // IllegalArgumentException from the settings, DateTimeParseException from maxSampleAge
            LOG.warn("Ignoring invalid telemetry.validation configuration, keeping previous settings: {}",
                    e.getMessage());
        }
    }

    @Override
    public IngestResult ingest(IngestRequest request) {
        if (request == null) {
            throw new InvalidRequestException("request is required");
        }
        ValidationSettings current = settings;
        Instant serverTime = clock.instant();
        List<Object> raw = request.samples();
        if (raw.isEmpty()) {
            throw new InvalidRequestException("samples must contain at least one sample");
        }
        if (raw.size() > current.maxBatchSize()) {
            throw new BatchTooLargeException(raw.size(), current.maxBatchSize());
        }
        ValidationResult validated = SampleValidator.validate(raw, serverTime, current);
        if (!validated.errors().isEmpty()) {
            throw new InvalidSamplesException(serverTime, validated.errors());
        }
        ChargerMetadata metadata = ChargerMetadataParser.parse(request.charger(), current);
        List<Sample> samples = validated.samples();
        String chargerId = request.chargerId();

        BatchOutcome outcome = store.inChargerTransaction(chargerId,
                tx -> commit(tx, samples, metadata, current));

        logSummary(chargerId, outcome);
        return new IngestResult(outcome.batchId(), outcome.recordedAt(), outcome.counts(), outcome.results());
    }

    /** The unit of work: re-runnable, no side effects outside the transaction (ADR 0009, 0010). */
    private BatchOutcome commit(ChargerTransaction tx, List<Sample> samples, ChargerMetadata metadata,
                                ValidationSettings current) {
        ChargerSnapshot snapshot = tx.snapshot();
        Instant recordedAt = snapshot.recordedAt();

        // 1. identity keys: stored keys of the batch's intervals, classified in batch order (ADR 0002)
        List<Instant> intervals = samples.stream().map(Sample::intervalStart).distinct().toList();
        Map<IngestClassifier.IdentityKey, Sample> stored = new HashMap<>();
        for (Revision revision : tx.revisionsInIntervals(intervals)) {
            stored.put(new IngestClassifier.IdentityKey(revision.intervalStart(), revision.sample().sequence()),
                    revision.sample());
        }
        SampleOutcome[] outcomes = IngestClassifier.classify(samples, stored);

        List<BeliefWindow.Candidate> created = new ArrayList<>();
        for (int i = 0; i < samples.size(); i++) {
            if (outcomes[i] == SampleOutcome.CREATED) {
                created.add(new BeliefWindow.Candidate(i, samples.get(i)));
            }
        }

        // 2. rating (ADR 0013)
        RatingDecision rating = RatedPowerResolver.decide(metadata.ratedPowerW(), snapshot.registeredRatedPowerW());

        // 3. plausibility against the belief merged with this batch (ADR 0005)
        Map<Integer, Set<QualityFlag>> flagsByIndex = new HashMap<>();
        if (!created.isEmpty()) {
            Instant first = created.stream().map(c -> c.sample().intervalStart()).min(Instant::compareTo).orElseThrow();
            Instant last = created.stream().map(c -> c.sample().intervalStart()).max(Instant::compareTo).orElseThrow();
            Map<Instant, Reading> storedInSpan = new HashMap<>();
            for (Reading reading : tx.beliefBetween(first, last)) {
                storedInSpan.put(reading.intervalStart(), reading);
            }
            Reading prev = tx.nearestEarlierWithEnergy(first).orElse(null);
            Reading next = tx.nearestLaterWithEnergy(last).orElse(null);
            BeliefWindow window = BeliefWindow.build(storedInSpan, prev, next, created);
            // highest sequence so far, starting from the stored one and growing with the batch in request order
            Long runningMaxSeq = snapshot.maxSourceSeq();
            Instant runningMaxSeqInterval = snapshot.maxSeqInterval();
            for (BeliefWindow.Candidate candidate : created) {
                EnumSet<QualityFlag> flags = PlausibilityChecker.check(candidate.sample(), candidate.index(),
                        rating.effectiveW(), current, runningMaxSeq, runningMaxSeqInterval, window);
                if (runningMaxSeq == null || candidate.sample().sequence() > runningMaxSeq) {
                    runningMaxSeq = candidate.sample().sequence();
                    runningMaxSeqInterval = candidate.sample().intervalStart();
                }
                if (rating.invalid()) {
                    flags.add(QualityFlag.RATED_POWER_INVALID);
                }
                if (rating.changed()) {
                    flags.add(QualityFlag.RATED_POWER_CHANGED);
                }
                flagsByIndex.put(candidate.index(), flags);
            }
        }

        // 4. write: batch row, then revisions, then the charger row (ADR 0010)
        int createdCount = 0;
        int duplicateCount = 0;
        int conflictCount = 0;
        int flaggedCount = 0;
        for (int i = 0; i < samples.size(); i++) {
            switch (outcomes[i]) {
                case CREATED -> {
                    createdCount++;
                    if (!flagsByIndex.get(i).isEmpty()) {
                        flaggedCount++;
                    }
                }
                case DUPLICATE -> duplicateCount++;
                case CONFLICT -> conflictCount++;
            }
        }
        IngestCounts counts = new IngestCounts(samples.size(), createdCount, duplicateCount, conflictCount,
                flaggedCount);
        long batchId = tx.insertBatch(counts);

        List<Revision> revisions = new ArrayList<>(createdCount);
        for (BeliefWindow.Candidate candidate : created) {
            revisions.add(new Revision(snapshot.chargerId(), batchId, recordedAt, rating.effectiveW(),
                    flagsByIndex.get(candidate.index()), candidate.sample()));
        }
        tx.insertRevisions(revisions);

        BeliefWindow.Candidate highest = null;
        for (BeliefWindow.Candidate candidate : created) {
            if (highest == null || candidate.sample().sequence() > highest.sample().sequence()) {
                highest = candidate;
            }
        }
        boolean raisesMaxSequence = highest != null
                && (snapshot.maxSourceSeq() == null || highest.sample().sequence() > snapshot.maxSourceSeq());
        tx.updateCharger(new ChargerUpdate(
                rating.registerUpdateW(),
                rating.changed() ? recordedAt : null,
                metadata.firmwareVersion(),
                raisesMaxSequence ? highest.sample().sequence() : null,
                raisesMaxSequence ? highest.sample().intervalStart() : null));

        List<SampleResult> results = new ArrayList<>(samples.size());
        for (int i = 0; i < samples.size(); i++) {
            Sample sample = samples.get(i);
            Set<QualityFlag> flags = outcomes[i] == SampleOutcome.CREATED
                    ? flagsByIndex.get(i) : Set.of();
            results.add(new SampleResult(i, sample.intervalStart(), sample.sequence(), outcomes[i], flags));
        }
        Integer changedFromW = rating.changed() ? snapshot.registeredRatedPowerW() : null;
        Integer changedToW = rating.changed() ? rating.registerUpdateW() : null;
        return new BatchOutcome(batchId, recordedAt, counts, results, changedFromW, changedToW);
    }

    private void logSummary(String chargerId, BatchOutcome outcome) {
        for (SampleResult result : outcome.results()) {
            if (result.outcome() == SampleOutcome.CONFLICT) {
                LOG.warn("CONFLICT charger={} interval={} sequence={}: same key, different content; first write kept",
                        chargerId, result.intervalStart(), result.sourceSequence());
            }
        }
        if (outcome.changedToW() != null) {
            LOG.info("rated power changed charger={} from={}W to={}W", chargerId, outcome.changedFromW(),
                    outcome.changedToW());
        }
        IngestCounts counts = outcome.counts();
        LOG.info("ingest charger={} batch={} samples={} created={} duplicate={} conflict={} flagged={}",
                chargerId, outcome.batchId(), counts.sampleCount(), counts.created(), counts.duplicate(),
                counts.conflict(), counts.flagged());
    }

    /** Result of one committed attempt of the unit of work. */
    record BatchOutcome(long batchId, Instant recordedAt, IngestCounts counts, List<SampleResult> results,
                        Integer changedFromW, Integer changedToW) {
    }
}
