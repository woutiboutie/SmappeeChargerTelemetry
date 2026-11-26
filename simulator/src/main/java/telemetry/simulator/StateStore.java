package telemetry.simulator;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Optional;

/**
 * Local store of one charger: state.json (crash-safe) and dead-letter.jsonl (append-only).
 * Writes go to a temporary file, are fsynced and then atomically renamed over the old state.
 */
final class StateStore {

    static final String STATE_FILE = "state.json";
    static final String DEAD_LETTER_FILE = "dead-letter.jsonl";

    private final Path directory;

    StateStore(Path directory) {
        this.directory = directory;
    }

    Path stateFile() {
        return directory.resolve(STATE_FILE);
    }

    Path deadLetterFile() {
        return directory.resolve(DEAD_LETTER_FILE);
    }

    /**
     * Reads state.json. Empty when there is none (first start, which triggers backfill). A state file that exists
     * but cannot be read stops the simulator: silently starting over would re-backfill or reset the sequence.
     */
    Optional<ChargerState> load() throws IOException {
        Path file = stateFile();
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Json.STATE_MAPPER.readValue(file.toFile(), ChargerState.class));
        } catch (IOException e) {
            throw new IllegalStateException("state file " + file + " is unreadable; refusing to start", e);
        }
    }

    /** Replaces state.json atomically: write temp, fsync, rename. A crash leaves the previous version intact. */
    void save(ChargerState state) throws IOException {
        Files.createDirectories(directory);
        byte[] bytes = Json.STATE_MAPPER.writeValueAsBytes(state);
        Path temp = directory.resolve(STATE_FILE + ".tmp");
        try (FileChannel channel = FileChannel.open(temp,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
        Files.move(temp, stateFile(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    /** Appends one line to dead-letter.jsonl and fsyncs it. */
    void appendDeadLetter(String jsonLine) {
        try {
            Files.createDirectories(directory);
            byte[] bytes = (jsonLine + "\n").getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel = FileChannel.open(deadLetterFile(),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + deadLetterFile(), e);
        }
    }
}
