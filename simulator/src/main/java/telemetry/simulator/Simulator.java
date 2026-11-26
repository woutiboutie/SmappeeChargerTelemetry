package telemetry.simulator;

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
            double factor = 1 + (random.nextBoolean() ? 1 : -1) * (0.02 + 0.08 * random.nextDouble());
            enqueue(new Sample(original.interval(), original.timestamp(), state.nextSequence++,
                    Math.round(original.energyWh() * factor), original.temperatureC()));
            LOG.log(System.Logger.Level.INFO, "fault CORRECTION: interval {0} re-emitted", original.interval());
        }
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
     * Flushes the buffer, oldest first, in batches of at most {@code batchLimit}, until it is empty. Retries
     * happen here, with backoff and sampling in between, so samples keep accumulating during an outage.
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
        boolean overlap = state.buffer.size() > 1 && !state.acked.isEmpty() && faults.fires(Fault.REPLAY_OVERLAP);

        batchLimit = config.maxBatchSize();
        int attempt = 0;
        int failures500 = 0;
        String lastKey = null;
        boolean first = true;
        while (!state.buffer.isEmpty()) {
            List<Sample> copies = first && overlap ? overlapCopies() : List.of();
            first = false;
            int buffered = Math.min(state.buffer.size(), batchLimit - copies.size());
            List<Sample> fromBuffer = new ArrayList<>(buffered);
            for (Sample sample : state.buffer) {
                if (fromBuffer.size() == buffered) {
                    break;
                }
                fromBuffer.add(sample);
            }
            List<Sample> batch = new ArrayList<>(copies);
            batch.addAll(fromBuffer);
            String key = fromBuffer.get(0).sequence() + "/" + batch.size();

            Uplink.Result result = uplink.post(Json.requestBody(rated, config.firmwareVersion(), batch));
            int status = result.status();

            if (status >= 200 && status < 300) {
                acknowledge(fromBuffer);
                persist();
                attempt = 0;
                failures500 = 0;
                lastKey = null;
                batchLimit = config.maxBatchSize();
            } else if (status == 413) {
                attempt = 0;
                failures500 = 0;
                lastKey = null;
                if (batch.size() == 1) {
                    deadLetter(fromBuffer, status, "413 single sample exceeds the body limit");
                    persist();
                } else {
                    batchLimit = Math.max(1, batch.size() / 2);
                    LOG.log(System.Logger.Level.WARNING, "413, halving batch to {0} samples", batchLimit);
                }
            } else if (status == 422) {
                attempt = 0;
                failures500 = 0;
                lastKey = null;
                List<Sample> rejected = rejectedSamples(result.body(), copies.size(), fromBuffer);
                if (rejected.isEmpty()) {
                    LOG.log(System.Logger.Level.WARNING, "422 without a usable index, dead-lettering the batch");
                    rejected = fromBuffer;
                }
                deadLetter(rejected, status, "422 unusable sample, resending the rest");
                persist();
            } else if (status == 400 || status == 415) {
                attempt = 0;
                failures500 = 0;
                lastKey = null;
                deadLetter(fromBuffer, status, status + " request rejected, batch dead-lettered");
                persist();
            } else if (status == 500) {
                failures500 = key.equals(lastKey) ? failures500 + 1 : 1;
                lastKey = key;
                if (failures500 >= config.poisonThreshold()) {
                    failures500 = 0;
                    lastKey = null;
                    if (batch.size() > 1) {
                        batchLimit = Math.max(1, (batch.size() + 1) / 2);
                        LOG.log(System.Logger.Level.WARNING, "batch failed {0} times with 500, bisecting to {1} samples",
                                config.poisonThreshold(), batchLimit);
                        continue;
                    }
                    LOG.log(System.Logger.Level.ERROR, "poison sample, sequence {0} interval {1}: dead-lettered after {2} 500s",
                            fromBuffer.get(0).sequence(), fromBuffer.get(0).interval(), config.poisonThreshold());
                    deadLetter(fromBuffer, status, "500 poison sample");
                    persist();
                    batchLimit = config.maxBatchSize();
                    continue;
                }
                attempt = retry(attempt, "500 server error");
            } else {
                // 503, timeouts, refused connections, and any other status: retry the same batch.
                failures500 = 0;
                lastKey = null;
                attempt = retry(attempt, result.transportFailed() ? "transport: " + result.error() : "status " + status);
            }
        }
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
        for (Sample ignored : sent) {
            Sample done = state.buffer.pollFirst();
            state.acked.addLast(done);
        }
        while (state.acked.size() > ACK_RING_SIZE) {
            state.acked.pollFirst();
        }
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
        state.buffer.removeAll(samples);
    }

    /** Buffered samples named by a 422 body; indices count from the start of the request array. */
    private static List<Sample> rejectedSamples(String body, int copyCount, List<Sample> fromBuffer) {
        Set<Integer> indices = new TreeSet<>();
        if (body != null) {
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
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                return List.of();
            }
        }
        List<Sample> rejected = new ArrayList<>();
        for (int index : indices) {
            int position = index - copyCount;
            if (position >= 0 && position < fromBuffer.size()) {
                rejected.add(fromBuffer.get(position));
            }
        }
        return rejected;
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

    /** Broken JSON, built from a copy of the oldest buffered sample and sent once. The buffer is never touched. */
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
