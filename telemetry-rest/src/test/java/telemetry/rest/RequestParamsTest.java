package telemetry.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class RequestParamsTest {

    @Test
    void parsesZuluAndExplicitOffsets() {
        assertThat(RequestParams.parseInstant("asOf", "2026-11-26T14:00:00Z"))
                .isEqualTo(Instant.parse("2026-11-26T14:00:00Z"));
        assertThat(RequestParams.parseInstant("asOf", "2026-11-26T14:00:00+01:00"))
                .isEqualTo(Instant.parse("2026-11-26T13:00:00Z"));
        assertThat(RequestParams.parseInstant("asOf", "2026-11-26T14:00:00.250-05:00"))
                .isEqualTo(Instant.parse("2026-11-26T19:00:00.250Z"));
    }

    @Test
    void rejectsOffsetlessTimes() {
        assertThatThrownBy(() -> RequestParams.parseInstant("from", "2026-11-26T14:00:00"))
                .isInstanceOfSatisfying(ProblemException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(400);
                    assertThat(e.getMessage()).contains("'from'").contains("ISO-8601");
                });
    }

    @Test
    void explainsPlusThatArrivedAsSpace() {
        assertThatThrownBy(() -> RequestParams.parseInstant("asOf", "2026-11-26T14:00:00 01:00"))
                .isInstanceOfSatisfying(ProblemException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(400);
                    assertThat(e.getMessage()).contains("%2B").contains("'+' means a space");
                });
    }

    @Test
    void requiredAndOptionalInstants() {
        assertThatThrownBy(() -> RequestParams.requiredInstant("to", null)).isInstanceOf(ProblemException.class);
        assertThatThrownBy(() -> RequestParams.requiredInstant("to", "  ")).isInstanceOf(ProblemException.class);
        assertThat(RequestParams.optionalInstant("asOf", null)).isNull();
        assertThat(RequestParams.optionalInstant("asOf", "")).isNull();
    }

    @Test
    void limitDefaultsAndRange() {
        assertThat(RequestParams.limit(null)).isEqualTo(100);
        assertThat(RequestParams.limit(" ")).isEqualTo(100);
        assertThat(RequestParams.limit("1")).isEqualTo(1);
        assertThat(RequestParams.limit("1000")).isEqualTo(1000);
        for (String bad : new String[] {"0", "1001", "-3", "abc", "1.5"}) {
            assertThatThrownBy(() -> RequestParams.limit(bad))
                    .as(bad)
                    .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.getStatus()).isEqualTo(400));
        }
    }

    @Test
    void chargerIdPattern() {
        assertThat(RequestParams.isValidChargerId("charger-001")).isTrue();
        assertThat(RequestParams.isValidChargerId("A.b_C-9")).isTrue();
        assertThat(RequestParams.isValidChargerId("x".repeat(64))).isTrue();
        assertThat(RequestParams.isValidChargerId("x".repeat(65))).isFalse();
        assertThat(RequestParams.isValidChargerId("")).isFalse();
        assertThat(RequestParams.isValidChargerId(null)).isFalse();
        assertThat(RequestParams.isValidChargerId("has space")).isFalse();
        assertThat(RequestParams.isValidChargerId("slash/inside")).isFalse();
        assertThat(RequestParams.isValidChargerId("trailing\n")).isFalse();
    }

    @Test
    void unreadableChargerIdIsUnknownOnReads() {
        assertThatThrownBy(() -> RequestParams.requireReadableChargerId("bad id"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.getStatus()).isEqualTo(404));
    }

    @Test
    void pathSegmentIsParsedWithoutTheQueryPlusHint() {
        assertThat(RequestParams.requiredPathInstant("intervalStart", "2026-11-26T14:00:00Z"))
                .isEqualTo(java.time.Instant.parse("2026-11-26T14:00:00Z"));
        assertThatThrownBy(() -> RequestParams.requiredPathInstant("intervalStart", "2026-11-26T14:00:00 01:00"))
                .isInstanceOf(ProblemException.class)
                .satisfies(e -> {
                    String detail = ((ProblemException) e).getMessage();
                    assertThat(detail).startsWith("path segment 'intervalStart'");
                    assertThat(detail).doesNotContain("space where");
                });
    }
}
