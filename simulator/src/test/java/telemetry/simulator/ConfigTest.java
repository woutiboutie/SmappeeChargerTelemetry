package telemetry.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ConfigTest {

    private static Map<String, String> minimal(String... keyValues) {
        java.util.HashMap<String, String> env = new java.util.HashMap<>();
        env.put("CHARGER_ID", "charger-001");
        for (int i = 0; i < keyValues.length; i += 2) {
            env.put(keyValues[i], keyValues[i + 1]);
        }
        return env;
    }

    @Test
    void appliesAdrDefaults() {
        Config config = Config.fromEnv(minimal());

        assertThat(config.profile()).isEqualTo(Profile.CLEAN);
        assertThat(config.ingestUrl()).isEqualTo("http://localhost:8080/api/v1");
        assertThat(config.ratedPowerW()).isEqualTo(22_000);
        assertThat(config.firmwareVersion()).isEqualTo("2.4.1");
        assertThat(config.pushInterval()).isEqualTo(Duration.ofMinutes(5));
        assertThat(config.pushOffsetSeconds()).isEmpty();
        assertThat(config.backfillHours()).isEqualTo(24);
        assertThat(config.bufferMaxSamples()).isEqualTo(2016);
        assertThat(config.maxBatchSize()).isEqualTo(500);
        assertThat(config.retryBase()).isEqualTo(Duration.ofSeconds(5));
        assertThat(config.retryMax()).isEqualTo(Duration.ofMinutes(5));
        assertThat(config.poisonThreshold()).isEqualTo(5);
        assertThat(config.stateDir()).isEqualTo(Path.of("/var/lib/charger"));
        assertThat(config.samplesUri().toString()).isEqualTo("http://localhost:8080/api/v1/chargers/charger-001/samples");
    }

    @Test
    void profileDefaultsApplyAndFaultOverridesWin() {
        Config config = Config.fromEnv(minimal(
                "PROFILE", "garbage",
                "FAULT_NEGATIVE_PROBABILITY", "0.5",
                "FAULT_HOT_PROBABILITY", ""));

        assertThat(config.faultProbabilities().get(Fault.NEGATIVE)).isEqualTo(0.5);
        assertThat(config.faultProbabilities().get(Fault.MALFORMED)).isEqualTo(0.05);
        assertThat(config.faultProbabilities().get(Fault.HOT)).isEqualTo(0.02);
        assertThat(config.faultProbabilities().get(Fault.OFFLINE)).isZero();
    }

    @Test
    void readsOverridesAndTrimsTheUrl() {
        Config config = Config.fromEnv(minimal(
                "INGEST_URL", "http://backend:8080/api/v1/",
                "PUSH_INTERVAL", "PT15M",
                "PUSH_OFFSET", "42",
                "RATED_POWER_W", "11000",
                "RETRY_BASE", "PT1S",
                "RETRY_MAX", "PT30S",
                "STATE_DIR", "/tmp/x"));

        assertThat(config.ingestUrl()).isEqualTo("http://backend:8080/api/v1");
        assertThat(config.pushInterval()).isEqualTo(Duration.ofMinutes(15));
        assertThat(config.pushOffsetSeconds()).contains(42);
        assertThat(config.ratedPowerW()).isEqualTo(11_000);
        assertThat(config.retryMax()).isEqualTo(Duration.ofSeconds(30));
        assertThat(config.stateDir()).isEqualTo(Path.of("/tmp/x"));
    }

    @Test
    void rejectsBadValues() {
        assertThatThrownBy(() -> Config.fromEnv(Map.of())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CHARGER_ID");
        assertThatThrownBy(() -> Config.fromEnv(minimal("CHARGER_ID", "bad id")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Config.fromEnv(minimal("PROFILE", "wild")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Config.fromEnv(minimal("PUSH_INTERVAL", "5m")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Config.fromEnv(minimal("PUSH_OFFSET", "300")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Config.fromEnv(minimal("FAULT_OFFLINE_PROBABILITY", "1.5")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Config.fromEnv(minimal("RETRY_BASE", "PT10S", "RETRY_MAX", "PT5S")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Config.fromEnv(minimal("MAX_BATCH_SIZE", "0")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
