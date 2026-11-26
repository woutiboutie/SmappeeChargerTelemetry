package telemetry.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import telemetry.api.Sample;
import telemetry.api.SampleOutcome;

/**
 * Classifies samples as CREATED, DUPLICATE or CONFLICT against the stored keys and earlier samples of the same batch
 * (ADR 0002). Pure: the caller loads the stored keys and performs the writes.
 */
final class IngestClassifier {

    private IngestClassifier() {
    }

    /** Identity of an emission: interval and charger-assigned sequence (ADR 0002). The charger is implicit. */
    record IdentityKey(Instant intervalStart, long sequence) {
    }

    /**
     * @param samples the validated samples in request order
     * @param stored samples already in the store, by identity key
     * @return one outcome per sample, in the same order
     */
    static SampleOutcome[] classify(List<Sample> samples, Map<IdentityKey, Sample> stored) {
        Map<IdentityKey, Sample> known = new HashMap<>(stored);
        SampleOutcome[] outcomes = new SampleOutcome[samples.size()];
        for (int i = 0; i < samples.size(); i++) {
            Sample sample = samples.get(i);
            IdentityKey key = new IdentityKey(sample.intervalStart(), sample.sequence());
            Sample prior = known.get(key);
            if (prior == null) {
                known.put(key, sample);
                outcomes[i] = SampleOutcome.CREATED;
            } else {
                outcomes[i] = sameContent(prior, sample) ? SampleOutcome.DUPLICATE : SampleOutcome.CONFLICT;
            }
        }
        return outcomes;
    }

    /** Compares the stored content after normalising to storage precision (ADR 0002). */
    static boolean sameContent(Sample a, Sample b) {
        return Objects.equals(a.energyWh(), b.energyWh())
                && Objects.equals(normalise(a.temperatureC()), normalise(b.temperatureC()));
    }

    private static BigDecimal normalise(BigDecimal temperature) {
        return temperature == null ? null : temperature.setScale(2, RoundingMode.HALF_UP);
    }
}
