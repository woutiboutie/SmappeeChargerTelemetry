package telemetry.core;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import telemetry.api.Reading;
import telemetry.api.Sample;

/**
 * The belief of one batch's span, as seen by the plausibility checks: the stored belief merged with the batch's own
 * CREATED samples (ADR 0005). The neighbours of an interval are looked up in this merged view.
 */
final class BeliefWindow {

    /** A reading with energy: interval and register value. */
    record Point(Instant intervalStart, long energyWh) {
    }

    /** A CREATED sample of this batch, with its position in the request. */
    record Candidate(int index, Sample sample) {
    }

    private final TreeMap<Instant, Long> energy = new TreeMap<>();
    private final Map<Instant, Long> storedSequence = new HashMap<>();
    private final Map<Instant, List<Candidate>> createdByInterval = new HashMap<>();
    private final Point prevOutsideSpan;
    private final Point nextOutsideSpan;

    private BeliefWindow(Point prevOutsideSpan, Point nextOutsideSpan) {
        this.prevOutsideSpan = prevOutsideSpan;
        this.nextOutsideSpan = nextOutsideSpan;
    }

    /**
     * @param storedInSpan stored belief for every interval of the batch span, any energy
     * @param prevWithEnergy nearest stored reading with energy before the span, or null
     * @param nextWithEnergy nearest stored reading with energy after the span, or null
     * @param created the CREATED samples of the batch
     */
    static BeliefWindow build(Map<Instant, Reading> storedInSpan, Reading prevWithEnergy, Reading nextWithEnergy,
                              List<Candidate> created) {
        BeliefWindow window = new BeliefWindow(point(prevWithEnergy), point(nextWithEnergy));
        for (Reading reading : storedInSpan.values()) {
            if (reading.energyWh() != null) {
                window.energy.put(reading.intervalStart(), reading.energyWh());
            }
            window.storedSequence.put(reading.intervalStart(), reading.sourceSequence());
        }
        // The batch is recorded after everything stored, so its winner per interval (greatest sequence, ADR 0003)
        // replaces the stored belief.
        Map<Instant, Candidate> winners = new HashMap<>();
        for (Candidate candidate : created) {
            Instant interval = candidate.sample().intervalStart();
            window.createdByInterval.computeIfAbsent(interval, k -> new ArrayList<>()).add(candidate);
            winners.merge(interval, candidate,
                    (a, b) -> a.sample().sequence() >= b.sample().sequence() ? a : b);
        }
        for (Map.Entry<Instant, Candidate> winner : winners.entrySet()) {
            Long value = winner.getValue().sample().energyWh();
            window.energy.remove(winner.getKey());
            if (value != null) {
                window.energy.put(winner.getKey(), value);
            }
        }
        return window;
    }

    /** Nearest interval strictly before {@code t} with energy in the merged belief. */
    Optional<Point> earlier(Instant t) {
        Map.Entry<Instant, Long> entry = energy.lowerEntry(t);
        if (entry != null) {
            return Optional.of(new Point(entry.getKey(), entry.getValue()));
        }
        return Optional.ofNullable(prevOutsideSpan);
    }

    /** Nearest interval strictly after {@code t} with energy in the merged belief. */
    Optional<Point> later(Instant t) {
        Map.Entry<Instant, Long> entry = energy.higherEntry(t);
        if (entry != null) {
            return Optional.of(new Point(entry.getKey(), entry.getValue()));
        }
        return Optional.ofNullable(nextOutsideSpan);
    }

    /**
     * True when a stored belief or another CREATED sample of this batch for the same interval has a greater sequence
     * than this one (flag OUT_OF_ORDER_SEQUENCE, ADR 0003).
     */
    boolean hasGreaterSequenceAt(Instant interval, long sequence, int selfIndex) {
        Long stored = storedSequence.get(interval);
        if (stored != null && sequence < stored) {
            return true;
        }
        for (Candidate other : createdByInterval.getOrDefault(interval, List.of())) {
            if (other.index() != selfIndex && other.sample().sequence() > sequence) {
                return true;
            }
        }
        return false;
    }

    private static Point point(Reading reading) {
        return reading == null ? null : new Point(reading.intervalStart(), reading.energyWh());
    }
}
