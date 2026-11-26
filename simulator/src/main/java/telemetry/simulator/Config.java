package telemetry.simulator;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Simulator configuration, read entirely from environment variables with the ADR 0012 defaults.
 *
 * @param chargerId            required, URL-safe charger id
 * @param ingestUrl            base URL including the API prefix, e.g. {@code http://backend:8080/api/v1}
 * @param profile              messiness profile
 * @param ratedPowerW          rated power in watts, reported in every push
 * @param firmwareVersion      reported firmware version
 * @param pushInterval         how often the buffer is flushed (samples are always taken on the 5-minute grid)
 * @param pushOffsetSeconds    fixed push offset, or empty to use the persisted or a random one
 * @param backfillHours        history generated on first start
 * @param bufferMaxSamples     bound of the FIFO buffer (drop-oldest when full)
 * @param maxBatchSize         maximum samples per request
 * @param retryBase            base of the full-jitter backoff
 * @param retryMax             cap of the full-jitter backoff
 * @param poisonThreshold      consecutive 500s for one batch before bisecting
 * @param stateDir             directory of state.json and dead-letter.jsonl
 * @param faultProbabilities   probability of every fault (profile default unless overridden)
 */
public record Config(
        String chargerId,
        String ingestUrl,
        Profile profile,
        int ratedPowerW,
        String firmwareVersion,
        Duration pushInterval,
        Optional<Integer> pushOffsetSeconds,
        int backfillHours,
        int bufferMaxSamples,
        int maxBatchSize,
        Duration retryBase,
        Duration retryMax,
        int poisonThreshold,
        Path stateDir,
        Map<Fault, Double> faultProbabilities) {

    private static final Pattern CHARGER_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    public Config {
        if (chargerId == null || !CHARGER_ID.matcher(chargerId).matches()) {
            throw new IllegalArgumentException("CHARGER_ID must match " + CHARGER_ID.pattern() + ", got: " + chargerId);
        }
        if (ingestUrl == null || ingestUrl.isBlank()) {
            throw new IllegalArgumentException("INGEST_URL must not be empty");
        }
        ingestUrl = ingestUrl.endsWith("/") ? ingestUrl.substring(0, ingestUrl.length() - 1) : ingestUrl;
        positive("RATED_POWER_W", ratedPowerW);
        positive("BACKFILL_HOURS", backfillHours, true);
        positive("BUFFER_MAX_SAMPLES", bufferMaxSamples);
        positive("MAX_BATCH_SIZE", maxBatchSize);
        positive("POISON_THRESHOLD", poisonThreshold);
        if (pushInterval == null || pushInterval.toSeconds() < 1 || !pushInterval.equals(Duration.ofSeconds(pushInterval.toSeconds()))) {
            throw new IllegalArgumentException("PUSH_INTERVAL must be a whole number of seconds, at least 1 second");
        }
        if (pushOffsetSeconds.isPresent()) {
            int offset = pushOffsetSeconds.get();
            if (offset < 0 || offset >= pushInterval.toSeconds()) {
                throw new IllegalArgumentException("PUSH_OFFSET must be in [0, PUSH_INTERVAL), got " + offset);
            }
        }
        if (retryBase == null || retryBase.isNegative() || retryBase.isZero()) {
            throw new IllegalArgumentException("RETRY_BASE must be positive");
        }
        if (retryMax == null || retryMax.compareTo(retryBase) < 0) {
            throw new IllegalArgumentException("RETRY_MAX must be at least RETRY_BASE");
        }
        faultProbabilities = Map.copyOf(faultProbabilities);
    }

    private static void positive(String name, long value) {
        positive(name, value, false);
    }

    private static void positive(String name, long value, boolean allowZero) {
        if (value < 0 || (!allowZero && value == 0)) {
            throw new IllegalArgumentException(name + " must be " + (allowZero ? "non-negative" : "positive") + ", got " + value);
        }
    }

    /** Full URL of the push endpoint for this charger (ADR 0004). */
    public URI samplesUri() {
        return URI.create(ingestUrl + "/chargers/" + chargerId + "/samples");
    }

    /** Builds the configuration from environment variables; blank values count as unset. */
    public static Config fromEnv(Map<String, String> env) {
        String chargerId = required(env, "CHARGER_ID");
        Profile profile = Profile.valueOf(value(env, "PROFILE", "clean").toUpperCase(Locale.ROOT));
        Map<Fault, Double> probabilities = new EnumMap<>(Fault.class);
        for (Fault fault : Fault.values()) {
            probabilities.put(fault, profile.defaultProbabilities().getOrDefault(fault, 0.0));
            String override = value(env, fault.envName(), null);
            if (override != null) {
                probabilities.put(fault, probability(fault.envName(), override));
            }
        }
        return new Config(
                chargerId,
                value(env, "INGEST_URL", "http://localhost:8080/api/v1"),
                profile,
                integer(env, "RATED_POWER_W", 22_000),
                value(env, "FIRMWARE_VERSION", "2.4.1"),
                duration(env, "PUSH_INTERVAL", Duration.ofMinutes(5)),
                optionalInteger(env, "PUSH_OFFSET"),
                integer(env, "BACKFILL_HOURS", 24),
                integer(env, "BUFFER_MAX_SAMPLES", 2016),
                integer(env, "MAX_BATCH_SIZE", 500),
                duration(env, "RETRY_BASE", Duration.ofSeconds(5)),
                duration(env, "RETRY_MAX", Duration.ofMinutes(5)),
                integer(env, "POISON_THRESHOLD", 5),
                Path.of(value(env, "STATE_DIR", "/var/lib/charger")),
                probabilities);
    }

    private static String value(Map<String, String> env, String name, String fallback) {
        String raw = env.get(name);
        return raw == null || raw.isBlank() ? fallback : raw.trim();
    }

    private static String required(Map<String, String> env, String name) {
        String raw = value(env, name, null);
        if (raw == null) {
            throw new IllegalArgumentException(name + " is required");
        }
        return raw;
    }

    private static int integer(Map<String, String> env, String name, int fallback) {
        String raw = value(env, name, null);
        if (raw == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be an integer, got: " + raw, e);
        }
    }

    private static Optional<Integer> optionalInteger(Map<String, String> env, String name) {
        String raw = value(env, name, null);
        return raw == null ? Optional.empty() : Optional.of(integer(env, name, 0));
    }

    private static Duration duration(Map<String, String> env, String name, Duration fallback) {
        String raw = value(env, name, null);
        if (raw == null) {
            return fallback;
        }
        try {
            return Duration.parse(raw);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(name + " must be an ISO-8601 duration such as PT5M, got: " + raw, e);
        }
    }

    private static double probability(String name, String raw) {
        try {
            double p = Double.parseDouble(raw);
            if (p < 0.0 || p > 1.0 || Double.isNaN(p)) {
                throw new IllegalArgumentException(name + " must be within [0, 1], got " + raw);
            }
            return p;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " must be a number within [0, 1], got " + raw, e);
        }
    }
}
