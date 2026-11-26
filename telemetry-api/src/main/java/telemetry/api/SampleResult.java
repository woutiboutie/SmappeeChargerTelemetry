package telemetry.api;

import java.time.Instant;
import java.util.Set;

/**
 * Outcome of one sample inside an ingest response (ADR 0011).
 *
 * @param index position of the sample in the request
 * @param intervalStart snapped interval of the sample
 * @param sourceSequence sequence of the sample
 * @param outcome CREATED, DUPLICATE or CONFLICT
 * @param flags flags of the stored revision; empty unless CREATED
 */
public record SampleResult(int index, Instant intervalStart, long sourceSequence, SampleOutcome outcome,
                           Set<QualityFlag> flags) {

    public SampleResult {
        Check.nonNegative(index, "index");
        Check.aligned(intervalStart, "intervalStart");
        Check.nonNegative(sourceSequence, "sourceSequence");
        Check.nonNull(outcome, "outcome");
        flags = Check.flags(flags);
    }
}
