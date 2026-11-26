package telemetry.rest;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonInclude;

import telemetry.api.ChargerInfo;
import telemetry.api.ChargerPage;
import telemetry.api.EnergyExclusion;
import telemetry.api.EnergyReport;
import telemetry.api.EnergyReset;
import telemetry.api.ExclusionReason;
import telemetry.api.IngestBatch;
import telemetry.api.IngestBatchList;
import telemetry.api.IngestResult;
import telemetry.api.LatestReading;
import telemetry.api.QualityFlag;
import telemetry.api.Reading;
import telemetry.api.ReadingAt;
import telemetry.api.ReadingPoint;
import telemetry.api.ReadingSeries;
import telemetry.api.Revision;
import telemetry.api.RevisionHistory;
import telemetry.api.SampleOutcome;
import telemetry.api.SampleResult;

/**
 * Response bodies of the REST API, one record per JSON shape (ADR 0011). The shapes are defined here, not by
 * the api records, so the wire format can change without touching the contract.
 */
public final class Bodies {

    private Bodies() {
    }

    /** A reading. {@code revisionCount} is present only in the latest-reading response (ADR 0008). */
    public record ReadingBody(Instant intervalStart, Long energyWh, BigDecimal temperatureC, Integer ratedPowerW,
                              long sourceSequence, Instant recordedAt, Set<QualityFlag> flags,
                              @JsonInclude(JsonInclude.Include.NON_NULL) Integer revisionCount) {

        static ReadingBody of(Reading r, Integer revisionCount) {
            return new ReadingBody(r.intervalStart(), r.energyWh(), r.temperatureC(), r.ratedPowerW(),
                    r.sourceSequence(), r.recordedAt(), r.flags(), revisionCount);
        }

        static ReadingBody of(Reading r) {
            return of(r, null);
        }
    }

    /** {@code GET /chargers/{id}/readings/latest}. */
    public record LatestBody(String chargerId, Instant lastPushAt, ReadingBody reading) {

        static LatestBody of(LatestReading l) {
            ReadingBody reading = l.reading() == null ? null : ReadingBody.of(l.reading(), l.revisionCount());
            return new LatestBody(l.chargerId(), l.lastPushAt(), reading);
        }
    }

    /** {@code GET /chargers/{id}/readings/{intervalStart}}. */
    public record ReadingAtBody(String chargerId, Instant asOf, ReadingBody reading) {

        static ReadingAtBody of(ReadingAt r) {
            return new ReadingAtBody(r.chargerId(), r.asOf(), r.reading() == null ? null : ReadingBody.of(r.reading()));
        }
    }

    /** {@code GET /chargers/{id}/readings?from&to}. */
    public record ReadingSeriesBody(String chargerId, Instant from, Instant to, Instant asOf, List<ReadingBody> items) {

        static ReadingSeriesBody of(ReadingSeries s) {
            return new ReadingSeriesBody(s.chargerId(), s.from(), s.to(), s.asOf(),
                    s.items().stream().map(ReadingBody::of).toList());
        }
    }

    /** One stored revision in a history. */
    public record RevisionBody(long batchId, Instant recordedAt, Integer ratedPowerW, Set<QualityFlag> flags,
                               Instant intervalStart, long sourceSequence, Instant reportedAt, Long energyWh,
                               BigDecimal temperatureC) {

        static RevisionBody of(Revision r) {
            return new RevisionBody(r.batchId(), r.recordedAt(), r.ratedPowerW(), r.flags(),
                    r.sample().intervalStart(), r.sample().sequence(), r.sample().reportedAt(),
                    r.sample().energyWh(), r.sample().temperatureC());
        }
    }

    /** {@code GET /chargers/{id}/readings/{intervalStart}/history}. */
    public record HistoryBody(String chargerId, Instant intervalStart, List<RevisionBody> items, long totalRevisions,
                              boolean truncated) {

        static HistoryBody of(RevisionHistory h) {
            return new HistoryBody(h.chargerId(), h.intervalStart(),
                    h.items().stream().map(RevisionBody::of).toList(), h.totalRevisions(), h.truncated());
        }
    }

    /** One charger, as in {@code GET /chargers/{id}}. */
    public record ChargerBody(String chargerId, Integer ratedPowerW, Instant ratedPowerChangedAt,
                              String firmwareVersion, Instant lastPushAt) {

        static ChargerBody of(ChargerInfo c) {
            return new ChargerBody(c.id(), c.ratedPowerW(), c.ratedPowerChangedAt(), c.firmwareVersion(),
                    c.lastPushAt());
        }
    }

    /** {@code GET /chargers}: one keyset page. {@code nextAfter} is null on the last page. */
    public record ChargerPageBody(List<ChargerBody> items, String nextAfter) {

        static ChargerPageBody of(ChargerPage p) {
            return new ChargerPageBody(p.items().stream().map(ChargerBody::of).toList(), p.nextAfter());
        }
    }

    /** One committed push in {@code GET /chargers/{id}/ingest-batches}. */
    public record BatchBody(long batchId, Instant receivedAt, int sampleCount, int created, int duplicate,
                            int conflict, int flagged) {

        static BatchBody of(IngestBatch b) {
            return new BatchBody(b.batchId(), b.receivedAt(), b.counts().sampleCount(), b.counts().created(),
                    b.counts().duplicate(), b.counts().conflict(), b.counts().flagged());
        }
    }

    /** {@code GET /chargers/{id}/ingest-batches}. */
    public record BatchListBody(String chargerId, List<BatchBody> items) {

        static BatchListBody of(IngestBatchList l) {
            return new BatchListBody(l.chargerId(), l.items().stream().map(BatchBody::of).toList());
        }
    }

    /** Counters of one push (ADR 0002). */
    public record IngestSummaryBody(int sampleCount, int created, int duplicate, int conflict, int flagged) {
    }

    /** Outcome of one sample in a push response. */
    public record SampleOutcomeBody(int index, Instant intervalStart, long sourceSequence, SampleOutcome outcome,
                                    Set<QualityFlag> flags) {

        static SampleOutcomeBody of(SampleResult s) {
            return new SampleOutcomeBody(s.index(), s.intervalStart(), s.sourceSequence(), s.outcome(), s.flags());
        }
    }

    /** {@code POST /chargers/{id}/samples} response, 200 (ADR 0004). */
    public record IngestBody(long batchId, Instant recordedAt, IngestSummaryBody summary,
                             List<SampleOutcomeBody> samples) {

        static IngestBody of(IngestResult r) {
            var c = r.summary();
            return new IngestBody(r.batchId(), r.recordedAt(),
                    new IngestSummaryBody(c.sampleCount(), c.created(), c.duplicate(), c.conflict(), c.flagged()),
                    r.samples().stream().map(SampleOutcomeBody::of).toList());
        }
    }

    /** A register value at one label (first or last reading of an energy report). */
    public record PointBody(Instant intervalStart, long energyWh) {

        static PointBody of(ReadingPoint p) {
            return p == null ? null : new PointBody(p.intervalStart(), p.energyWh());
        }
    }

    /** Coverage of an energy range in readings (ADR 0007). */
    public record CoverageBody(int expectedReadings, int presentReadings, int missingReadings) {
    }

    /** A counter reset in an energy range. */
    public record ResetBody(Instant intervalStart, long fromWh, long toWh) {

        static ResetBody of(EnergyReset r) {
            return new ResetBody(r.intervalStart(), r.fromWh(), r.toWh());
        }
    }

    /** A reading left out of an energy total. */
    public record ExclusionBody(Instant intervalStart, long energyWh, ExclusionReason reason) {

        static ExclusionBody of(EnergyExclusion e) {
            return new ExclusionBody(e.intervalStart(), e.energyWh(), e.reason());
        }
    }

    /** {@code GET /chargers/{id}/energy} (ADR 0007). */
    public record EnergyBody(String chargerId, Instant from, Instant to, Instant asOf, Long energyWh, boolean complete,
                             PointBody firstReading, PointBody lastReading, CoverageBody coverage,
                             List<ResetBody> resets, List<ExclusionBody> excluded) {

        static EnergyBody of(EnergyReport r) {
            var c = r.coverage();
            return new EnergyBody(r.chargerId(), r.from(), r.to(), r.asOf(), r.energyWh(), r.complete(),
                    PointBody.of(r.firstReading()), PointBody.of(r.lastReading()),
                    new CoverageBody(c.expectedReadings(), c.presentReadings(), c.missingReadings()),
                    r.resets().stream().map(ResetBody::of).toList(),
                    r.excluded().stream().map(ExclusionBody::of).toList());
        }
    }

    /** One dependency check in the health report. */
    public record CheckBody(String name, String status) {
    }

    /** {@code GET /health}. */
    public record HealthBody(String status, List<CheckBody> checks) {
    }
}
