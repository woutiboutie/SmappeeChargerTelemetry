import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Closed-loop stress test for the telemetry REST API. Single-file Java 21 program, no dependencies:
 *
 * <pre>
 *   java perf/StressTest.java run --base http://localhost:8080 --label baseline --out perf/results
 *   java perf/StressTest.java compare perf/results/baseline.tsv perf/results/after.tsv
 * </pre>
 *
 * A run seeds read chargers, then executes a fixed list of stages. Each stage runs N virtual users for a fixed time
 * after a warm-up; every request's latency and status are recorded per endpoint. Results go to {@code <label>.tsv}
 * (machine-readable, used by compare) and {@code <label>.md} (human-readable).
 */
public class StressTest {

    static final Duration INTERVAL = Duration.ofMinutes(5);

    // ---- configuration (overridable with --key value) ----
    static String base = "http://localhost:8080";
    static String label = "run";
    static Path out = Path.of("perf/results");
    static int stageSeconds = 30;
    static int warmupSeconds = 5;
    static int seedChargers = 40;
    static int seedDays = 7;
    static Path statsFile;

    static HttpClient http;
    static String runId;
    static Instant seedEnd;

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            usage();
            return;
        }
        switch (args[0]) {
            case "run" -> {
                parseOptions(Arrays.copyOfRange(args, 1, args.length));
                run();
            }
            case "compare" -> compare(Path.of(args[1]), Path.of(args[2]), args.length > 3 ? Path.of(args[3]) : null);
            default -> usage();
        }
    }

    static void usage() {
        System.out.println("usage: java StressTest.java run [--base URL] [--label NAME] [--out DIR] [--stage-seconds N]"
                + " [--warmup-seconds N] [--seed-chargers N] [--seed-days N] [--stats CONTAINER_STATS.tsv]");
        System.out.println("       java StressTest.java compare BASELINE.tsv AFTER.tsv [OUT.md]");
    }

    static void parseOptions(String[] args) {
        if (args.length % 2 != 0) {
            throw new IllegalArgumentException("options come in pairs (--key value): " + String.join(" ", args));
        }
        for (int i = 0; i + 1 < args.length; i += 2) {
            String value = args[i + 1];
            switch (args[i]) {
                case "--base" -> base = value.replaceAll("/$", "");
                case "--label" -> label = value;
                case "--out" -> out = Path.of(value);
                case "--stage-seconds" -> stageSeconds = Integer.parseInt(value);
                case "--warmup-seconds" -> warmupSeconds = Integer.parseInt(value);
                case "--seed-chargers" -> seedChargers = Integer.parseInt(value);
                case "--seed-days" -> seedDays = Integer.parseInt(value);
                case "--stats" -> statsFile = Path.of(value);
                default -> throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
        if (seedDays < 2 || seedChargers < 1 || stageSeconds < 1 || warmupSeconds < 0) {
            throw new IllegalArgumentException("need --seed-days >= 2 (the read mix asks for 1-day series),"
                    + " --seed-chargers >= 1, --stage-seconds >= 1, --warmup-seconds >= 0");
        }
    }

    // ======================================================================================================
    // run
    // ======================================================================================================

    static void run() throws Exception {
        http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .build();
        runId = Long.toString(System.currentTimeMillis() % 1_000_000_000L, 36);
        Files.createDirectories(out);
        waitForHealth();

        // Seed data ends 10 days ago (well within maxSampleAge), aligned to the 5-minute grid.
        seedEnd = align(Instant.now().minus(Duration.ofDays(10)));
        long t0 = System.nanoTime();
        seed();
        System.out.printf(Locale.ROOT, "seeded %d chargers x %d days in %.1f s%n", seedChargers, seedDays,
                (System.nanoTime() - t0) / 1e9);

        List<StageResult> results = new ArrayList<>();
        // name, ingest VUs, ingest batch size, read VUs
        results.add(stage("ingest-live c=16", 16, 1, 0));
        results.add(stage("ingest-live c=64", 64, 1, 0));
        results.add(stage("ingest-backlog c=16 batch=100", 16, 100, 0));
        results.add(stage("read-mix c=16", 0, 0, 16));
        results.add(stage("read-mix c=64", 0, 0, 64));
        results.add(stage("mixed ingest c=32 + read c=32", 32, 1, 32));

        Thread.sleep(3000); // one more container-stats sample after the last window
        results = withCpu(results);
        writeTsv(results, out.resolve(label + ".tsv"));
        writeMarkdown(results, out.resolve(label + ".md"));
        System.out.println("wrote " + out.resolve(label + ".tsv") + " and " + out.resolve(label + ".md"));
    }

    static void waitForHealth() throws Exception {
        for (int i = 0; i < 120; i++) {
            try {
                var res = http.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/health")).build(),
                        HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() == 200) {
                    return;
                }
            } catch (IOException ignored) {
                // not up yet
            }
            Thread.sleep(1000);
        }
        throw new IllegalStateException("backend not healthy at " + base);
    }

    // ---- seed ----

    static String seedCharger(int i) {
        return "perf-" + runId + "-seed-" + i;
    }

    /** Seeds read chargers: seedDays of 5-minute samples in batches of 288, plus ~5% corrections (revisions). */
    static void seed() throws Exception {
        int perCharger = seedDays * 288;
        Instant start = seedEnd.minus(INTERVAL.multipliedBy(perCharger - 1L));
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (int c = 0; c < seedChargers; c++) {
                int charger = c;
                futures.add(pool.submit(() -> {
                    long seq = 0;
                    long energy = 1_000_000;
                    List<String> batch = new ArrayList<>();
                    List<String> corrections = new ArrayList<>();
                    for (int k = 0; k < perCharger; k++) {
                        Instant ts = start.plus(INTERVAL.multipliedBy(k));
                        energy += ThreadLocalRandom.current().nextInt(0, 1500);
                        batch.add(sampleJson(ts, ++seq, energy));
                        if (ThreadLocalRandom.current().nextInt(20) == 0) {
                            corrections.add(ts + "|" + energy);
                        }
                        if (batch.size() == 288 || k == perCharger - 1) {
                            post(seedCharger(charger), batch, true);
                            batch.clear();
                        }
                    }
                    // corrections: same interval, higher sequence, slightly different value (a new revision)
                    for (String correction : corrections) {
                        String[] parts = correction.split("\\|");
                        batch.add(sampleJson(Instant.parse(parts[0]), ++seq, Long.parseLong(parts[1]) + 1));
                        if (batch.size() == 100) {
                            post(seedCharger(charger), batch, true);
                            batch.clear();
                        }
                    }
                    if (!batch.isEmpty()) {
                        post(seedCharger(charger), batch, true);
                    }
                    return null;
                }));
            }
            for (var f : futures) {
                f.get();
            }
        }
    }

    // ---- stages ----

    /** Per-endpoint latency and status recorder; only records while the stage's measurement window is open. */
    static final class Recorder {
        final Map<String, List<long[]>> chunks = new ConcurrentHashMap<>();
        final Map<String, Map<Integer, AtomicLong>> statuses = new ConcurrentHashMap<>();
        volatile boolean recording;

        void record(String endpoint, long nanos, int status) {
            if (!recording) {
                return;
            }
            statuses.computeIfAbsent(endpoint, k -> new ConcurrentHashMap<>())
                    .computeIfAbsent(status, k -> new AtomicLong()).incrementAndGet();
            List<long[]> list = chunks.computeIfAbsent(endpoint, k -> java.util.Collections.synchronizedList(
                    new ArrayList<>()));
            list.add(new long[] {nanos});
        }
    }

    record EndpointStats(String endpoint, long count, long errors, double rps, double p50, double p95, double p99,
                         double max, double mean, String statusSummary) {
    }

    record StageResult(String name, double seconds, long requests, long errors, double rps, double samplesPerSec,
                       List<EndpointStats> endpoints, long startMs, long endMs, Map<String, Double> cpuPercent) {
    }

    static StageResult stage(String name, int ingestVus, int batchSize, int readVus) throws Exception {
        System.out.println("stage: " + name);
        Recorder rec = new Recorder();
        AtomicBoolean stop = new AtomicBoolean();
        AtomicLong samplesStored = new AtomicLong();
        String stripped = name.replaceAll("[^a-z0-9]+", "");
        String stageTag = stripped.substring(0, Math.min(12, stripped.length()));
        // live chargers start 80 days back so the run never walks past now
        Instant liveStart = align(Instant.now().minus(Duration.ofDays(80)));
        List<Thread> threads = new ArrayList<>();
        for (int v = 0; v < ingestVus; v++) {
            String charger = "perf-" + runId + "-" + stageTag + "-" + v;
            threads.add(Thread.ofVirtual().start(() -> ingestLoop(charger, liveStart, batchSize, rec, stop,
                    samplesStored)));
        }
        for (int v = 0; v < readVus; v++) {
            threads.add(Thread.ofVirtual().start(() -> readLoop(rec, stop)));
        }
        Thread.sleep(warmupSeconds * 1000L);
        long storedAtStart = samplesStored.get();
        rec.recording = true;
        long startMs = System.currentTimeMillis();
        long start = System.nanoTime();
        Thread.sleep(stageSeconds * 1000L);
        rec.recording = false;
        long endMs = System.currentTimeMillis();
        double seconds = (System.nanoTime() - start) / 1e9;
        long storedInWindow = samplesStored.get() - storedAtStart;
        stop.set(true);
        for (Thread t : threads) {
            t.join(30_000);
        }
        Thread.sleep(2000); // let the backend drain before the next stage

        List<EndpointStats> endpoints = new ArrayList<>();
        long total = 0;
        long errors = 0;
        for (String endpoint : new java.util.TreeSet<>(rec.chunks.keySet())) {
            List<long[]> raw = rec.chunks.get(endpoint);
            long[] lat;
            synchronized (raw) {
                lat = raw.stream().mapToLong(a -> a[0]).toArray();
            }
            Arrays.sort(lat);
            Map<Integer, AtomicLong> st = rec.statuses.get(endpoint);
            long err = st.entrySet().stream().filter(e -> e.getKey() >= 400 || e.getKey() < 100)
                    .mapToLong(e -> e.getValue().get()).sum();
            String summary = st.entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .map(e -> (e.getKey() == 0 ? "io" : e.getKey().toString()) + ":" + e.getValue().get())
                    .reduce((a, b) -> a + " " + b).orElse("");
            double mean = Arrays.stream(lat).average().orElse(0) / 1e6;
            endpoints.add(new EndpointStats(endpoint, lat.length, err, lat.length / seconds, pct(lat, 50),
                    pct(lat, 95), pct(lat, 99), lat.length == 0 ? 0 : lat[lat.length - 1] / 1e6, mean, summary));
            total += lat.length;
            errors += err;
        }
        StageResult r = new StageResult(name, seconds, total, errors, total / seconds, storedInWindow / seconds,
                endpoints, startMs, endMs, Map.of());
        System.out.printf(Locale.ROOT, "  %,d requests, %.1f req/s, %d errors, %.0f samples/s%n", r.requests(),
                r.rps(), r.errors(), r.samplesPerSec());
        for (EndpointStats e : endpoints) {
            System.out.printf(Locale.ROOT, "    %-16s n=%-7d p50=%7.1f p95=%7.1f p99=%7.1f max=%7.1f ms  [%s]%n",
                    e.endpoint(), e.count(), e.p50(), e.p95(), e.p99(), e.max(), e.statusSummary());
        }
        return r;
    }

    static double pct(long[] sorted, double p) {
        if (sorted.length == 0) {
            return 0;
        }
        int idx = (int) Math.ceil(p / 100.0 * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, idx))] / 1e6;
    }

    /** One charger pushing consecutive intervals as fast as the backend answers (closed loop). */
    static void ingestLoop(String chargerBase, Instant start, int batchSize, Recorder rec, AtomicBoolean stop,
                           AtomicLong stored) {
        int generation = 0;
        String charger = chargerBase;
        long seq = 0;
        long energy = 5_000_000;
        Instant next = start;
        // stay well inside the accepted window: roll over to a fresh charger before reaching the present
        Instant limit = Instant.now().minus(Duration.ofDays(1));
        List<String> batch = new ArrayList<>(batchSize);
        while (!stop.get()) {
            if (next.plus(INTERVAL.multipliedBy(batchSize)).isAfter(limit)) {
                charger = chargerBase + "-g" + (++generation);
                seq = 0;
                next = start;
            }
            batch.clear();
            for (int i = 0; i < batchSize; i++) {
                energy += ThreadLocalRandom.current().nextInt(0, 1500);
                batch.add(sampleJson(next, ++seq, energy));
                next = next.plus(INTERVAL);
            }
            String endpoint = batchSize == 1 ? "POST samples" : "POST samples x" + batchSize;
            String target = charger;
            int status = timed(rec, endpoint, () -> post(target, batch, false));
            if (status == 200 && rec.recording) {
                stored.addAndGet(batchSize);
            }
        }
    }

    /** Weighted read mix over the seeded chargers. */
    static void readLoop(Recorder rec, AtomicBoolean stop) {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        int perCharger = seedDays * 288;
        Instant seedStart = seedEnd.minus(INTERVAL.multipliedBy(perCharger - 1L));
        while (!stop.get()) {
            String charger = seedCharger(rnd.nextInt(seedChargers));
            Instant interval = seedStart.plus(INTERVAL.multipliedBy(rnd.nextInt(perCharger)));
            String c = "/api/v1/chargers/" + charger;
            int roll = rnd.nextInt(100);
            if (roll < 30) {
                timed(rec, "GET latest", () -> get(c + "/readings/latest"));
            } else if (roll < 50) {
                timed(rec, "GET reading", () -> get(c + "/readings/" + interval));
            } else if (roll < 65) {
                Instant from = seedStart.plus(INTERVAL.multipliedBy(rnd.nextInt(perCharger - 288)));
                Instant to = from.plus(INTERVAL.multipliedBy(287));
                timed(rec, "GET series 1d", () -> get(c + "/readings?from=" + enc(from) + "&to=" + enc(to)));
            } else if (roll < 80) {
                timed(rec, "GET energy 7d", () -> get(c + "/energy?from=" + enc(seedStart) + "&to=" + enc(seedEnd)));
            } else if (roll < 88) {
                timed(rec, "GET history", () -> get(c + "/readings/" + interval + "/history?limit=20"));
            } else if (roll < 95) {
                timed(rec, "GET batches", () -> get(c + "/ingest-batches?limit=20"));
            } else {
                timed(rec, "GET chargers", () -> get("/api/v1/chargers?limit=50"));
            }
        }
    }

    @FunctionalInterface
    interface Call {
        int call() throws Exception;
    }

    static int timed(Recorder rec, String endpoint, Call call) {
        long t = System.nanoTime();
        int status;
        try {
            status = call.call();
        } catch (Exception e) {
            status = 0;
        }
        rec.record(endpoint, System.nanoTime() - t, status);
        return status;
    }

    static int get(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30)).GET()
                .build();
        HttpResponse<byte[]> res = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        return res.statusCode();
    }

    static int post(String charger, List<String> samples, boolean mustSucceed) throws Exception {
        String body = "{\"charger\":{\"ratedPowerW\":22000,\"firmwareVersion\":\"perf-1.0\"},\"samples\":["
                + String.join(",", samples) + "]}";
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/api/v1/chargers/" + charger + "/samples"))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (mustSucceed && res.statusCode() != 200) {
            throw new IllegalStateException("seed push failed " + res.statusCode() + ": " + res.body());
        }
        return res.statusCode();
    }

    static String sampleJson(Instant ts, long seq, long energy) {
        double temp = 20 + ThreadLocalRandom.current().nextInt(0, 200) / 10.0;
        return "{\"timestamp\":\"" + ts + "\",\"sequence\":" + seq + ",\"energyWh\":" + energy
                + ",\"temperatureC\":" + String.format(Locale.ROOT, "%.1f", temp) + "}";
    }

    static Instant align(Instant t) {
        long s = t.getEpochSecond();
        return Instant.ofEpochSecond(s - Math.floorMod(s, INTERVAL.getSeconds())).truncatedTo(ChronoUnit.SECONDS);
    }

    static String enc(Instant t) {
        return URLEncoder.encode(t.toString(), StandardCharsets.UTF_8);
    }

    /**
     * Average CPU per container over each stage's measurement window, from cumulative CPU-ns samples
     * (time_ms, name, cpu_ns, mem). 100 % is one core. Uses the samples nearest the window edges.
     */
    static List<StageResult> withCpu(List<StageResult> results) throws IOException {
        if (statsFile == null || !Files.exists(statsFile)) {
            return results;
        }
        Map<String, List<long[]>> byContainer = new java.util.TreeMap<>();
        List<String> lines = Files.readAllLines(statsFile);
        for (String line : lines.subList(1, lines.size())) {
            String[] cols = line.split("\t");
            if (cols.length < 3) {
                continue;
            }
            try {
                String name = cols[1].replaceAll("^.*?-([a-z]+)-\\d+$", "$1");
                byContainer.computeIfAbsent(name, k -> new ArrayList<>())
                        .add(new long[] {Long.parseLong(cols[0].trim()), Long.parseLong(cols[2].trim())});
            } catch (NumberFormatException ignored) {
                // partial line
            }
        }
        List<StageResult> out = new ArrayList<>();
        for (StageResult r : results) {
            Map<String, Double> cpu = new java.util.TreeMap<>();
            for (var e : byContainer.entrySet()) {
                long[] first = null;
                long[] last = null;
                for (long[] sample : e.getValue()) {
                    if (sample[0] >= r.startMs() && sample[0] <= r.endMs()) {
                        if (first == null) {
                            first = sample;
                        }
                        last = sample;
                    }
                }
                if (first != null && last[0] - first[0] >= 5000) {
                    cpu.put(e.getKey(), (last[1] - first[1]) / 1e6 / (last[0] - first[0]) * 100);
                }
            }
            out.add(new StageResult(r.name(), r.seconds(), r.requests(), r.errors(), r.rps(), r.samplesPerSec(),
                    r.endpoints(), r.startMs(), r.endMs(), cpu));
        }
        return out;
    }

    static String cpuSummary(StageResult r) {
        return r.cpuPercent().entrySet().stream()
                .map(e -> String.format(Locale.ROOT, "%s %.0f%%", e.getKey(), e.getValue()))
                .reduce((a, b) -> a + ", " + b).orElse("");
    }

    // ======================================================================================================
    // output
    // ======================================================================================================

    static void writeTsv(List<StageResult> results, Path file) throws IOException {
        StringBuilder sb = new StringBuilder(
                "stage\tendpoint\tcount\terrors\trps\tp50\tp95\tp99\tmax\tmean\tstage_rps\tstage_samples_per_sec\tcpu\n");
        for (StageResult r : results) {
            sb.append(String.format(Locale.ROOT, "%s\t*\t%d\t%d\t%.2f\t\t\t\t\t\t%.2f\t%.2f\t%s%n", r.name(),
                    r.requests(), r.errors(), r.rps(), r.rps(), r.samplesPerSec(), cpuSummary(r)));
            for (EndpointStats e : r.endpoints()) {
                sb.append(String.format(Locale.ROOT, "%s\t%s\t%d\t%d\t%.2f\t%.2f\t%.2f\t%.2f\t%.2f\t%.2f\t\t\t%n",
                        r.name(), e.endpoint(), e.count(), e.errors(), e.rps(), e.p50(), e.p95(), e.p99(), e.max(),
                        e.mean()));
            }
        }
        Files.writeString(file, sb);
    }

    static void writeMarkdown(List<StageResult> results, Path file) throws IOException {
        StringBuilder sb = new StringBuilder("# Stress test: " + label + "\n\n");
        sb.append(String.format(Locale.ROOT, "Run %s against %s; %d s per stage after %d s warm-up; seed %d chargers x %d"
                + " days.%n%n", Instant.now().truncatedTo(ChronoUnit.SECONDS), base, stageSeconds, warmupSeconds,
                seedChargers, seedDays));
        for (StageResult r : results) {
            sb.append(String.format(Locale.ROOT, "## %s%n%n%,d requests, **%.1f req/s**, %d errors", r.name(),
                    r.requests(), r.rps(), r.errors()));
            if (r.samplesPerSec() > 0) {
                sb.append(String.format(Locale.ROOT, ", %.0f samples stored/s", r.samplesPerSec()));
            }
            if (!r.cpuPercent().isEmpty()) {
                sb.append("; CPU (100 % = one core): ").append(cpuSummary(r));
            }
            sb.append("\n\n| Endpoint | n | req/s | p50 ms | p95 ms | p99 ms | max ms | statuses |\n");
            sb.append("|---|---:|---:|---:|---:|---:|---:|---|\n");
            for (EndpointStats e : r.endpoints()) {
                sb.append(String.format(Locale.ROOT, "| %s | %d | %.1f | %.1f | %.1f | %.1f | %.1f | %s |%n",
                        e.endpoint(), e.count(), e.rps(), e.p50(), e.p95(), e.p99(), e.max(), e.statusSummary()));
            }
            sb.append('\n');
        }
        Files.writeString(file, sb);
    }

    // ======================================================================================================
    // compare
    // ======================================================================================================

    static void compare(Path baselineFile, Path afterFile, Path outFile) throws IOException {
        Map<String, String[]> before = readTsv(baselineFile);
        Map<String, String[]> after = readTsv(afterFile);
        StringBuilder sb = new StringBuilder();
        sb.append("| Stage | Endpoint | req/s before | req/s after | Δ | p50 before | p50 after | p95 before"
                + " | p95 after | p99 before | p99 after | errors before/after |\n");
        sb.append("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|\n");
        for (var entry : after.entrySet()) {
            if (!before.containsKey(entry.getKey())) {
                String[] a = entry.getValue();
                System.err.println("only in " + afterFile + ": " + a[0] + " / " + a[1]);
            }
        }
        for (var entry : before.entrySet()) {
            String[] b = entry.getValue();
            String[] a = after.get(entry.getKey());
            if (a == null) {
                System.err.println("only in " + baselineFile + ": " + b[0] + " / " + b[1]);
                continue;
            }
            double rb = Double.parseDouble(b[4]);
            double ra = Double.parseDouble(a[4]);
            boolean total = b[1].equals("*");
            sb.append(String.format(Locale.ROOT, "| %s | %s | %.1f | %.1f | %s | %s | %s | %s | %s | %s | %s | %s / %s |%n",
                    total ? "**" + b[0] + "**" : "", total ? "**all**" : b[1], rb, ra, delta(rb, ra),
                    b[5], a[5], b[6], a[6], b[7], a[7], b[3], a[3]));
        }
        if (outFile != null) {
            Files.writeString(outFile, sb);
            System.out.println("wrote " + outFile);
        }
        System.out.print(sb);
    }

    static String delta(double before, double after) {
        if (before == 0) {
            return "n/a";
        }
        return String.format(Locale.ROOT, "%+.0f%%", (after - before) / before * 100);
    }

    static Map<String, String[]> readTsv(Path file) throws IOException {
        Map<String, String[]> rows = new LinkedHashMap<>();
        List<String> lines = Files.readAllLines(file);
        for (String line : lines.subList(1, lines.size())) {
            String[] cols = line.split("\t", -1);
            rows.put(cols[0] + "|" + cols[1], cols);
        }
        return rows;
    }
}
