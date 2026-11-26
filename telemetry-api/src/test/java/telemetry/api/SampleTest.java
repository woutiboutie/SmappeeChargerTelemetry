package telemetry.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class SampleTest {

    private static final Instant GRID = Instant.parse("2026-11-26T14:05:00Z");
    private static final Instant REPORTED = Instant.parse("2026-11-26T14:05:02Z");

    @Test
    void acceptsEnergyOnlyAndTemperatureOnlySamples() {
        var energyOnly = new Sample(REPORTED, GRID, 1, 100L, null);
        var temperatureOnly = new Sample(REPORTED, GRID, 2, null, new BigDecimal("31.50"));

        assertThat(energyOnly.energyWh()).isEqualTo(100L);
        assertThat(temperatureOnly.temperatureC()).isEqualByComparingTo("31.50");
    }

    @Test
    void rejectsSampleWithoutAnyMeasurement() {
        assertThatThrownBy(() -> new Sample(REPORTED, GRID, 1, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no measurement");
    }

    @Test
    void rejectsIntervalNotOnFiveMinuteGrid() {
        assertThatThrownBy(() -> new Sample(REPORTED, Instant.parse("2026-11-26T14:02:00Z"), 1, 1L, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("5-minute boundary");
        assertThatThrownBy(() -> new Sample(REPORTED, Instant.parse("2026-11-26T14:05:00.000001Z"), 1, 1L, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNegativeEnergyAndSequence() {
        assertThatThrownBy(() -> new Sample(REPORTED, GRID, 1, -1L, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Sample(REPORTED, GRID, -1, 1L, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requiresTemperatureAtStorageScale() {
        assertThatThrownBy(() -> new Sample(REPORTED, GRID, 1, null, new BigDecimal("31.5")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("scale 2");
    }

    @Test
    void intervalsAlignmentHelper() {
        assertThat(Intervals.isAligned(Instant.parse("1969-12-31T23:55:00Z"))).isTrue();
        assertThat(Intervals.isAligned(Instant.parse("2026-11-26T14:00:30Z"))).isFalse();
        assertThat(Intervals.LENGTH.toMinutes()).isEqualTo(5);
    }
}
