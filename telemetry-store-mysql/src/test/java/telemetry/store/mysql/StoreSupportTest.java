package telemetry.store.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.TimeZone;
import org.junit.jupiter.api.Test;
import telemetry.api.QualityFlag;
import telemetry.api.TelemetryUnavailableException;

/** Plain unit tests of the JDBC helpers: time conversion, flag encoding and SQL error translation. */
class StoreSupportTest {

    @Test
    void utcConversionIsIndependentOfTheJvmDefaultZone() {
        TimeZone previous = TimeZone.getDefault();
        try {
            for (String zone : new String[] {"UTC", "Asia/Kolkata", "America/St_Johns", "Pacific/Chatham"}) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone));
                Instant instant = Instant.parse("2026-11-26T14:05:00.123456Z");
                LocalDateTime wall = Sql.toUtc(instant);
                assertThat(wall).isEqualTo(LocalDateTime.of(2026, 11, 26, 14, 5, 0, 123_456_000));
                assertThat(Sql.fromUtc(wall)).isEqualTo(instant);
            }
        } finally {
            TimeZone.setDefault(previous);
        }
        assertThat(Sql.toUtc(null)).isNull();
        assertThat(Sql.fromUtc(null)).isNull();
    }

    @Test
    void flagsRoundTripThroughSetLiteral() {
        assertThat(Sql.encodeFlags(Set.of())).isEmpty();
        assertThat(Sql.decodeFlags("")).isEmpty();
        assertThat(Sql.decodeFlags(null)).isEmpty();
        Set<QualityFlag> flags = Set.of(QualityFlag.CLOCK_DRIFT, QualityFlag.SEQUENCE_RESET);
        assertThat(Sql.decodeFlags(Sql.encodeFlags(flags))).isEqualTo(flags);
    }

    @Test
    void placeholdersMatchCount() {
        assertThat(Sql.placeholders(1)).isEqualTo("?");
        assertThat(Sql.placeholders(3)).isEqualTo("?,?,?");
    }

    @Test
    void lockWaitTimeoutBecomesUnavailableWithRetryAfter() {
        RuntimeException translated = Sql.unchecked(new SQLException("lock", "HY000", 1205));
        assertThat(translated).isInstanceOf(TelemetryUnavailableException.class);
        assertThat(((TelemetryUnavailableException) translated).getRetryAfter()).isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    void deadlockIsMarkedForRetry() {
        assertThat(Sql.unchecked(new SQLException("deadlock", "40001", 1213))).isInstanceOf(DeadlockRetry.class);
    }

    @Test
    void timeoutsAndConnectionFailuresAreUnavailable() {
        assertThat(Sql.unchecked(new SQLException("interrupted", "70100", 1317)))
                .isInstanceOf(TelemetryUnavailableException.class);
        assertThat(Sql.unchecked(new SQLTimeoutException("timeout")))
                .isInstanceOf(TelemetryUnavailableException.class);
        assertThat(Sql.unchecked(new SQLNonTransientConnectionException("refused")))
                .isInstanceOf(TelemetryUnavailableException.class);
        assertThat(Sql.unchecked(new SQLException("comm", "08S01", 0)))
                .isInstanceOf(TelemetryUnavailableException.class);
    }

    @Test
    void anythingElseIsAnUnexpectedStoreFailure() {
        RuntimeException translated = Sql.unchecked(new SQLException("duplicate", "23000", 1062));
        assertThat(translated).isInstanceOf(StoreException.class).hasCauseInstanceOf(SQLException.class);
    }
}
