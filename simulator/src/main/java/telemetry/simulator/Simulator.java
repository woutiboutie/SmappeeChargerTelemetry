package telemetry.simulator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.random.RandomGenerator;
import java.util.stream.Collectors;

/**
 * The charger: measures on the 5-minute grid, buffers, and pushes according to ADR 0004 and ADR 0012.
 *
 * <p>Single-threaded. {@link #start()} loads or creates the state (backfilling on first start), {@link #tick()} takes
 * the due samples and pushes when a push is due, and {@link #run()} loops over {@code tick} and the sleeper.
 */
final class Simulator {

    /** Sleeps between steps. The real one blocks the thread; tests advance a fake clock. */
    interface Sleeper {
        void sleep(Duration duration);
    }

    /** Samples are taken on this grid, which is the backend's data model (ADR 0006). */
    static final Duration GRID = Duration.ofMinutes(5);

    /** Acknowledged samples kept for REPLAY_OVERLAP and CORRECTION (state.json ring). */
    static final int ACK_RING_SIZE = 20;

    /** Largest change a CORRECTION makes to a past reading, in Wh (a small fraction of one interval). */
    static final int CORRECTION_MAX_WH = 50;

    private static final int OVERLAP_MAX = 5;
    private static final System.Logger LOG = System.getLogger("telemetry.simulator");

    private final Config config;
    private final Clock clock;
    private final RandomGenerator random;
    private final Sleeper sleeper;
    private final Uplink uplink;
    private final StateStore store;
    private final FaultInjector faults;

    private ChargerState state;
    private Instant nextPush;
    private int batchLimit;

    Simulator(Config config, Clock clock, RandomGenerator random, Sleeper sleeper, Uplink uplink, StateStore store) {
        this.config = config;
        this.clock = clock;
        this.random = random;
        this.sleeper = sleeper;
        this.uplink = uplink;
        this.store = store;
        this.faults = new FaultInjector(config.faultProbabilities(), random);
        this.batchLimit = config.maxBatchSize();
    }

    /**
     * Loads state.json, or on first start generates {@code BACKFILL_HOURS} of history. Samples missed while the
     * charger was not running are generated, so a restart continues the same device without re-backfilling.
     */
    void start() throws IOException {
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        Optional<ChargerState> loaded = store.load();
        boolean fresh = loaded.isEmpty();
        state = loaded.orElseGet(ChargerState::new);
        if (fresh) {
            state.register = 100_000 + random.nextLong(1_900_000);
            // Backfill covers the BACKFILL_HOURS before the latest grid point, so start from one step before it.
            state.lastInterval = floorToGrid(now).minus(Duration.ofHours(config.backfillHours()));
            LOG.log(System.Logger.Level.INFO, "charger {0}: empty state, backfilling {1} hours",
                    config.chargerId(), config.backfillHours());
        } else {
            LOG.log(System.Logger.Level.INFO, "charger {0}: resuming, last interval {1}, next sequence {2}, buffered {3}",
                    config.chargerId(), state.lastInterval, state.nextSequence, state.buffer.size());
        }
        resolvePushOffset();
        sampleUpTo(now);
        persist();
        if (fresh || !state.buffer.isEmpty()) {
            pushCycle();
        }
        nextPush = nextPushAfter(clock.instant());
        LOG.log(System.Logger.Level.INFO, "charger {0}: profile {1}, pushes at {2} + {3} s, next push {4}",
                config.chargerId(), config.profile(), config.pushInterval(), state.pushOffsetSeconds, nextPush);
    }

    /** Runs forever: measure, push when due, sleep until the next thing is due. */
    void run() throws IOException {
        start();
        while (true) {
            sleeper.sleep(tick());
        }
    }

    /**
     * One step: takes the samples that are due and pushes if a push is due.
     *
     * @return how long to sleep before the next step
     */
    Duration tick() {
        sampleUpTo(clock.instant());
        if (!clock.instant().isBefore(nextPush)) {
            pushCycle();
            nextPush = nextPushAfter(clock.instant());
        }
        Instant now = clock.instant();
        Instant nextSample = state.lastInterval.plus(GRID);
        Instant wake = nextPush.isBefore(nextSample) ? nextPush : nextSample;
        Duration wait = Duration.between(now, wake);
        return wait.isNegative() || wait.isZero() ? Duration.ofMillis(1) : wait;
    }

    /** Fault counters (tests and diagnostics). */
    FaultInjector faults() {
        return faults;
    }

    ChargerState state() {
        return state;
    }

    // ----- sampling ---------------------------------------------------------------------------------------

    /** Measures every grid interval up to and including the grid point at or before {@code now}. */
    private void sampleUpTo(Instant now) {
        Instant latest = floorToGrid(now);
        boolean changed = false;
        Instant next = state.lastInterval.plus(GRID);
        while (!next.isAfter(latest)) {
            measure(next);
            state.lastInterval = next;
            next = next.plus(GRID);
            changed = true;
        }
        if (changed) {
            persist();
        }
    }

    private void measure(Instant interval) {
        if (state.offlineRemaining == 0 && faults.fires(Fault.OFFLINE)) {
            state.offlineRemaining = 3 + random.nextInt(10);
            LOG.log(System.Logger.Level.INFO, "fault OFFLINE: no pushes for {0} intervals", state.offlineRemaining);
        }
        if (faults.fires(Fault.METER_SWAP)) {
            state.register = random.nextBoolean() ? 0 : random.nextLong(1_000_000L);
            LOG.log(System.Logger.Level.WARNING, "fault METER_SWAP: register reset to {0} Wh", state.register);
        }
        if (state.deratedRemaining == 0 && faults.fires(Fault.DERATE)) {
            state.deratedRemaining = 12 + random.nextInt(37);
            LOG.log(System.Logger.Level.INFO, "fault DERATE: rating reduced for {0} intervals", state.deratedRemaining);
        }

        int powerW = nextPowerW();
        if (state.deratedRemaining > 0) {
            powerW = Math.min(powerW, deratedRatingW());
        }

        boolean negative = faults.fires(Fault.NEGATIVE);
        if (!negative && faults.fires(Fault.JUMP)) {
            // An impossible increment on the meter itself: it stays in the register from here on.
            long spike = (long) config.ratedPowerW() * GRID.toMinutes() / 60 * (3 + random.nextInt(8));
            state.register += spike;
            LOG.log(System.Logger.Level.INFO, "fault JUMP: register +{0} Wh", spike);
        }
        long energyWh = negative ? -(1 + random.nextInt(1000)) : state.register;

        double temperature = 20.0 + 15.0 * powerW / config.ratedPowerW() + random.nextGaussian() * 0.5;
        temperature = round2(temperature);
        if (faults.fires(Fault.HOT)) {
            temperature = round2(95.0 + 15.0 * random.nextDouble());
        }
        Double reportedTemperature = faults.fires(Fault.NO_TEMPERATURE) ? null : temperature;

        Instant timestamp = interval;
        if (faults.fires(Fault.CLOCK_DRIFT)) {
            long seconds = 5 + random.nextInt(86);
            timestamp = interval.plusSeconds(random.nextBoolean() ? seconds : -seconds);
        }

        enqueue(new Sample(interval, timestamp, state.nextSequence++, energyWh, reportedTemperature));
        state.register += (long) powerW * GRID.toMinutes() / 60;
        if (state.offlineRemaining > 0) {
            state.offlineRemaining--;
        }
        if (state.deratedRemaining > 0) {
            state.deratedRemaining--;
        }

        if (!state.acked.isEmpty() && faults.fires(Fault.CORRECTION)) {
            List<Sample> past = new ArrayList<>(state.acked);
            Sample original = past.get(random.nextInt(past.size()));
            long corrected = plausibleCorrection(original, past);
            enqueue(new Sample(original.interval(), original.timestamp(), state.nextSequence++,
                    corrected, original.temperatureC()));
            LOG.log(System.Logger.Level.INFO, "fault CORRECTION: interval {0} re-emitted, {1} Wh instead of {2} Wh",
                    original.interval(), corrected, original.energyWh());
        }
    }

    /**
     * A small revision of a past reading: at most {@link #CORRECTION_MAX_WH} away from the original and kept between
     * its acknowledged neighbours, so it reads as a plain new revision, not a meter swap or a jump.
     */
    private long plausibleCorrection(Sample original, List<Sample> past) {
        Sample previous = null;
        Sample next = null;
        for (Sample candidate : past) {
            if (candidate.interval().isBefore(original.interval())
                    && (previous == null || candidate.interval().isAfter(previous.interval()))) {
                previous = candidate;
            }
            if (candidate.interval().isAfter(original.interval())
                    && (next == null || candidate.interval().isBefore(next.interval()))) {
                next = candidate;
            }
        }
        long low = original.energyWh() - CORRECTION_MAX_WH;
        long high = original.energyWh() + CORRECTION_MAX_WH;
        if (previous != null) {
            low = Math.max(low, previous.energyWh());
        }
        if (next != null) {
            high = Math.min(high, next.energyWh());
        }
        if (low > high) {
            return original.energyWh();
        }
        long delta = (random.nextBoolean() ? 1 : -1) * (1 + random.nextInt(CORRECTION_MAX_WH));
        return Math.max(low, Math.min(high, original.energyWh() + delta));
    }

    /** Next watts from the charging session plan; starts a new session when idle and lucky. */
    private int nextPowerW() {
        if (state.sessionIndex >= state.sessionPlan.size()) {
            state.sessionPlan = new ArrayList<>();
            state.sessionIndex = 0;
            if (random.nextDouble() < SessionModel.START_PROBABILITY) {
                state.sessionPlan = SessionModel.plan(random, config.ratedPowerW());
                LOG.log(System.Logger.Level.INFO, "charging session started, {0} intervals planned",
                        state.sessionPlan.size());
            }
        }
        if (state.sessionIndex < state.sessionPlan.size()) {
            return state.sessionPlan.get(state.sessionIndex++);
        }
        return 0;
    }

    /** The rating reported in pushes: half of the configured rating while derated (22 kW becomes 11 kW). */
    private int reportedRatingW() {
        return state.deratedRemaining > 0 ? deratedRatingW() : config.ratedPowerW();
    }

    private int deratedRatingW() {
        return config.ratedPowerW() / 2;
    }

    /** Write-ahead: the sample is in the buffer (and state is persisted by the caller) before any send. */
    private void enqueue(Sample sample) {
        while (state.buffer.size() >= config.bufferMaxSamples()) {
            Sample dropped = state.buffer.pollFirst();
            LOG.log(System.Logger.Level.WARNING, "buffer full ({0} samples): dropped oldest, sequence {1}, interval {2}",
                    config.bufferMaxSamples(), dropped.sequence(), dropped.interval());
        }
        state.buffer.addLast(sample);
    }

    private void resolvePushOffset() {
        if (config.pushOffsetSeconds().isPresent()) {
            state.pushOffsetSeconds = config.pushOffsetSeconds().get();
        } else if (state.pushOffsetSeconds == null) {
            long pushSeconds = config.pushInterval().toSeconds();
            int bound = (int) Math.min(60, pushSeconds - 1);
            state.pushOffsetSeconds = random.nextInt(bound + 1);
        }
    }

    // ----- pushing ----------------------------------------------------------------------------------------

    /**
     * Flushes the buffer, oldest first, in batches of at most {@code batchLimit}, until it is empty. Each batch is
     * frozen once and retried with the identical body (ADR 0012), see {@link #flush}.
     */
    void pushCycle() {
        if (state.offlineRemaining > 0) {
            LOG.log(System.Logger.Level.INFO, "offline, not pushing ({0} buffered)", state.buffer.size());
            return;
        }
        if (state.buffer.isEmpty()) {
            return;
        }
        Integer rated = reportedRatingW();
        if (faults.fires(Fault.BAD_RATING)) {
            rated = badRating();
        }
        if (faults.fires(Fault.MALFORMED)) {
            sendMalformed(rated);
        }

        batchLimit = config.maxBatchSize();
        // Replayed copies ride along with the first batch only; they are dropped once that batch settles.
        List<Sample> copies = state.buffer.size() > 1 && !state.acked.isEmpty() && faults.fires(Fault.REPLAY_OVERLAP)
                ? overlapCopies() : List.of();
        while (!state.buffer.isEmpty()) {
            List<Sample> buffered = nextBuffered(batchLimit - copies.size());
            flush(copies, buffered, rated);
            copies = List.of();
        }
    }

    /**
     * Sends one frozen batch until it gets an outcome that is not a retry. The body is built once and every retry
     * resends it unchanged, so the poison counter and the backoff refer to the same request. Samples measured during
     * backoff stay in the buffer for a later batch.
     */
    private void flush(List<Sample> copies, List<Sample> buffered, Integer rated) {
        List<Sample> batch = new ArrayList<>(copies);
        batch.addAll(buffered);
        String body = Json.requestBody(rated, config.firmwareVersion(), batch);
        persist();

        int attempt = 0;
        int failures500 = 0;
        boolean after500 = false;
        while (true) {
            Uplink.Result result = uplink.post(body);
            int status = result.status();

            if (status >= 200 && status < 300) {
                acknowledge(buffered);
                persist();
                return;
            }
            if (status == 500) {
                // The backoff starts afresh when the outcome class changes, so earlier 503s do not slow the poison check.
                if (!after500) {
                    attempt = 0;
                }
                after500 = true;
                failures500++;
                if (failures500 < config.poisonThreshold()) {
                    attempt = retry(attempt, "500 server error");
                    continue;
                }
                poisoned(batch, buffered);
                persist();
                return;
            }
            if (status == 413) {
                if (batch.size() == 1) {
                    deadLetter(buffered, status, "413 single sample exceeds the body limit");
                } else {
                    batchLimit = Math.max(1, batch.size() / 2);
                    LOG.log(System.Logger.Level.WARNING, "413, halving batch to {0} samples", batchLimit);
                }
                persist();
                return;
            }
            if (status == 422) {
                unprocessable(copies.size(), buffered, result.body());
                persist();
                return;
            }
            if (status == 400 || status == 415) {
                deadLetter(buffered, status, status + " request rejected, batch dead-lettered");
                persist();
                return;
            }
            // 503, timeouts, refused connections and other statuses: retry the identical batch.
            if (after500) {
                attempt = 0;
            }
            after500 = false;
            failures500 = 0;
            attempt = retry(attempt, result.transportFailed() ? "transport: " + result.error() : "status " + status);
        }
    }

    /** A 422 dead-letters the buffered samples its body names; the rest is resent in the next batch. */
    private void unprocessable(int copyCount, List<Sample> buffered, String body) {
        Set<Integer> indices = rejectedIndices(body);
        List<Sample> rejected = new ArrayList<>();
        for (int index : indices) {
            int position = index - copyCount;
            if (position >= 0 && position < buffered.size()) {
                rejected.add(buffered.get(position));
            }
        }
        if (!rejected.isEmpty()) {
            deadLetter(rejected, 422, "422 unusable sample, resending the rest");
        } else if (copyCount > 0) {
            LOG.log(System.Logger.Level.INFO, "422 named no buffered sample, resending without the replayed copies");
        } else {
            // Guarantees progress: a 422 that names nothing usable must not stall the buffer.
            LOG.log(System.Logger.Level.WARNING, "422 without a usable index, dead-lettering the batch");
            deadLetter(buffered, 422, "422 without usable indices, batch dead-lettered");
        }
    }

    /** POISON_THRESHOLD consecutive 500s for one frozen batch: bisect, or dead-letter the single poison sample. */
    private void poisoned(List<Sample> batch, List<Sample> buffered) {
        if (batch.size() > 1) {
            batchLimit = Math.max(1, (batch.size() + 1) / 2);
            LOG.log(System.Logger.Level.WARNING, "batch failed {0} times with 500, bisecting to {1} samples",
                    config.poisonThreshold(), batchLimit);
            return;
        }
        LOG.log(System.Logger.Level.ERROR, "poison sample, sequence {0} interval {1}: dead-lettered after {2} 500s",
                buffered.get(0).sequence(), buffered.get(0).interval(), config.poisonThreshold());
        deadLetter(buffered, 500, "500 poison sample");
    }

    /** The next up to {@code limit} buffered samples, oldest first. */
    private List<Sample> nextBuffered(int limit) {
        List<Sample> out = new ArrayList<>(Math.min(limit, state.buffer.size()));
        for (Sample sample : state.buffer) {
            if (out.size() >= limit) {
                break;
            }
            out.add(sample);
        }
        return out;
    }

    /** Backoff sleep, then sampling for the time slept. Returns the next attempt number. */
    private int retry(int attempt, String reason) {
        Duration delay = Backoff.delay(attempt, config.retryBase(), config.retryMax(), random);
        LOG.log(System.Logger.Level.WARNING, "push failed ({0}), retrying in {1} ms, {2} buffered",
                reason, delay.toMillis(), state.buffer.size());
        sleeper.sleep(delay.isZero() ? Duration.ofMillis(1) : delay);
        sampleUpTo(clock.instant());
        return attempt + 1;
    }

    private void acknowledge(List<Sample> sent) {
        state.acked.addAll(sent);
        while (state.acked.size() > ACK_RING_SIZE) {
            state.acked.pollFirst();
        }
        removeFromBuffer(sent);
    }

    /** Removes samples from the buffer and appends them to dead-letter.jsonl. */
    private void deadLetter(List<Sample> samples, int status, String reason) {
        for (Sample sample : samples) {
            ObjectNode line = Json.MAPPER.createObjectNode();
            line.put("at", clock.instant().toString());
            line.put("chargerId", config.chargerId());
            line.put("status", status);
            line.put("reason", reason);
            line.put("interval", sample.interval().toString());
            line.set("sample", Json.wireSample(sample));
            store.appendDeadLetter(Json.write(line));
            LOG.log(System.Logger.Level.WARNING, "dead-lettered sequence {0} ({1})", sample.sequence(), reason);
        }
        removeFromBuffer(samples);
    }

    /** Removes by sequence, so samples already dropped by the bounded buffer are simply absent. */
    private void removeFromBuffer(List<Sample> samples) {
        Set<Long> sequences = samples.stream().map(Sample::sequence).collect(Collectors.toSet());
        state.buffer.removeIf(sample -> sequences.contains(sample.sequence()));
    }

    /** The indices named by a 422 body's {@code errors}; empty when the body is unparseable or names none. */
    private static Set<Integer> rejectedIndices(String body) {
        Set<Integer> indices = new TreeSet<>();
        if (body == null) {
            return indices;
        }
        try {
            JsonNode errors = Json.MAPPER.readTree(body).path("errors");
            if (errors.isArray()) {
                for (JsonNode error : errors) {
                    JsonNode index = error.get("index");
                    if (index != null && index.canConvertToInt()) {
                        indices.add(index.asInt());
                    }
                }
            }
        } catch (JsonProcessingException e) {
            return new TreeSet<>();
        }
        return indices;
    }

    /** Replays up to {@code OVERLAP_MAX} of the most recent acknowledged samples in front of the buffer. */
    private List<Sample> overlapCopies() {
        int count = Math.min(Math.min(OVERLAP_MAX, state.acked.size()), batchLimit - 1);
        if (count < 1) {
            return List.of();
        }
        int howMany = 1 + random.nextInt(count);
        List<Sample> acked = new ArrayList<>(state.acked);
        List<Sample> copies = new ArrayList<>(acked.subList(acked.size() - howMany, acked.size()));
        LOG.log(System.Logger.Level.INFO, "fault REPLAY_OVERLAP: resending {0} acknowledged samples", howMany);
        return copies;
    }

    /**
     * Broken JSON, built from a copy of the oldest buffered sample and sent once. The buffer is never touched. A 400
     * is dead-lettered as the raw garbage, so the probe shows up in dead-letter.jsonl.
     */
    private void sendMalformed(Integer rated) {
        Sample head = state.buffer.peekFirst();
        if (head == null) {
            return;
        }
        String valid = Json.requestBody(rated, config.firmwareVersion(), List.of(head));
        String broken = valid.substring(0, 1 + random.nextInt(valid.length() - 1));
        Uplink.Result result = uplink.post(broken);
        LOG.log(System.Logger.Level.INFO, "fault MALFORMED: sent {0} broken bytes, answered {1}",
                broken.length(), result.status());
        if (result.status() == 400) {
            ObjectNode line = Json.MAPPER.createObjectNode();
            line.put("at", clock.instant().toString());
            line.put("chargerId", config.chargerId());
            line.put("status", 400);
            line.put("reason", "MALFORMED probe: broken JSON rejected");
            line.put("body", broken);
            store.appendDeadLetter(Json.write(line));
        }
    }

    private Integer badRating() {
        return switch (random.nextInt(3)) {
            case 0 -> null;
            case 1 -> 0;
            default -> 5_000_000;
        };
    }

    // ----- helpers ----------------------------------------------------------------------------------------

    /** Next push time: the first instant after {@code now} of the form k * PUSH_INTERVAL + PUSH_OFFSET. */
    Instant nextPushAfter(Instant now) {
        long periodMs = config.pushInterval().toMillis();
        long offsetMs = state.pushOffsetSeconds * 1000L;
        long k = Math.floorDiv(now.toEpochMilli() - offsetMs, periodMs) + 1;
        return Instant.ofEpochMilli(k * periodMs + offsetMs);
    }

    static Instant floorToGrid(Instant instant) {
        long seconds = instant.getEpochSecond();
        return Instant.ofEpochSecond(seconds - Math.floorMod(seconds, GRID.getSeconds()));
    }

    private void persist() {
        try {
            store.save(state);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("cannot persist state to " + store.stateFile(), e);
        }
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
