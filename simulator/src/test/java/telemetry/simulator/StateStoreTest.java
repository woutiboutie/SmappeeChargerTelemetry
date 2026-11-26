package telemetry.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StateStoreTest {

    @TempDir
    Path dir;

    private static ChargerState sample(long sequence) {
        ChargerState state = new ChargerState();
        state.nextSequence = sequence;
        state.register = 1_234_567;
        state.lastInterval = Instant.parse("2026-11-26T14:00:00Z");
        state.pushOffsetSeconds = 17;
        state.sessionPlan = new java.util.ArrayList<>(List.of(1000, 2000, 3000));
        state.sessionIndex = 1;
        state.offlineRemaining = 2;
        state.deratedRemaining = 9;
        state.buffer.add(new Sample(Instant.parse("2026-11-26T13:55:00Z"), Instant.parse("2026-11-26T13:55:03Z"),
                sequence - 2, 1_000, 31.5));
        state.buffer.add(new Sample(Instant.parse("2026-11-26T14:00:00Z"), Instant.parse("2026-11-26T14:00:00Z"),
                sequence - 1, 2_000, null));
        state.acked.add(new Sample(Instant.parse("2026-11-26T13:50:00Z"), Instant.parse("2026-11-26T13:50:00Z"),
                sequence - 3, 500, 30.0));
        return state;
    }

    @Test
    void roundTripsEveryField() throws IOException {
        StateStore store = new StateStore(dir);
        store.save(sample(42));

        Optional<ChargerState> loaded = store.load();

        assertThat(loaded).isPresent();
        ChargerState state = loaded.get();
        assertThat(state.nextSequence).isEqualTo(42);
        assertThat(state.register).isEqualTo(1_234_567);
        assertThat(state.lastInterval).isEqualTo(Instant.parse("2026-11-26T14:00:00Z"));
        assertThat(state.pushOffsetSeconds).isEqualTo(17);
        assertThat(state.sessionPlan).containsExactly(1000, 2000, 3000);
        assertThat(state.sessionIndex).isEqualTo(1);
        assertThat(state.offlineRemaining).isEqualTo(2);
        assertThat(state.deratedRemaining).isEqualTo(9);
        assertThat(state.buffer).containsExactly(sample(42).buffer.toArray(new Sample[0]));
        assertThat(state.acked).containsExactly(sample(42).acked.toArray(new Sample[0]));
    }

    @Test
    void missingStateMeansFirstStart() throws IOException {
        assertThat(new StateStore(dir).load()).isEmpty();
    }

    @Test
    void leftoverTemporaryFileFromACrashDoesNotAffectTheLastGoodState() throws IOException {
        StateStore store = new StateStore(dir);
        store.save(sample(10));
        // A crash between writing the temp file and the rename leaves a partial temp file behind.
        Files.writeString(dir.resolve(StateStore.STATE_FILE + ".tmp"), "{\"nextSequence\": 99, \"buff", StandardCharsets.UTF_8);

        assertThat(store.load().orElseThrow().nextSequence).isEqualTo(10);

        store.save(sample(11));

        assertThat(store.load().orElseThrow().nextSequence).isEqualTo(11);
        assertThat(dir.resolve(StateStore.STATE_FILE + ".tmp")).doesNotExist();
    }

    @Test
    void unreadableStateStopsTheSimulatorInsteadOfStartingOver() throws IOException {
        Files.writeString(dir.resolve(StateStore.STATE_FILE), "not json", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> new StateStore(dir).load())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("refusing to start");
    }

    @Test
    void deadLetterLinesAreAppended() {
        StateStore store = new StateStore(dir);
        store.appendDeadLetter("{\"a\":1}");
        store.appendDeadLetter("{\"b\":2}");

        assertThat(Path.of(dir.resolve(StateStore.DEAD_LETTER_FILE).toString())).hasContent("{\"a\":1}\n{\"b\":2}\n");
    }
}
