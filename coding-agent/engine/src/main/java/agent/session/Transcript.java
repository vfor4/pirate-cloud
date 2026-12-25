package agent.session;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes down everything that happens in a session, one JSON object per line. Lines are only ever added. Even a
 * rewind or a summary is one more line, so nothing gets lost.
 */
public final class Transcript implements AutoCloseable {

    static final String FILE = "transcript.jsonl";
    private static final ObjectMapper JSON =
            new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private final Path file;
    private final FileChannel lock;
    private boolean paused;
    private boolean failed;

    /** @throws IOException also if another window has this session open. Two writers would mix up the history. */
    public Transcript(Path folder) throws IOException {
        Files.createDirectories(folder);
        file = folder.resolve(FILE);
        lock = FileChannel.open(folder.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        boolean locked;
        try {
            locked = lock.tryLock() != null; // the operating system frees it, even if we crash
        } catch (OverlappingFileLockException e) {
            locked = false;
        }
        if (!locked) {
            lock.close();
            throw new IOException("This session is already open somewhere else.");
        }
        repairEnd();
    }

    /** A crash can leave half a line at the end. Finish it, so that it does not swallow the next one. */
    private void repairEnd() throws IOException {
        if (!Files.exists(file) || Files.size(file) == 0) return;
        try (var channel = FileChannel.open(file, StandardOpenOption.READ)) {
            var last = ByteBuffer.allocate(1);
            channel.read(last, channel.size() - 1);
            if (last.get(0) == '\n') return;
        }
        Files.writeString(file, "\n", StandardOpenOption.APPEND);
    }

    public synchronized void write(SessionEvent event) {
        if (paused || failed) return;
        try {
            Files.writeString(file, JSON.writeValueAsString(event) + "\n", StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            failed = true; // the agent can go on working, you just cannot resume this session later
            System.err.println("The transcript stopped, cannot write " + file + ": " + e);
        }
    }

    /** While this runs, nothing is written. So playing old events again does not record them a second time. */
    void withoutWriting(Runnable action) {
        boolean before = paused; // one replayed event may call this again
        paused = true;
        try {
            action.run();
        } finally {
            paused = before;
        }
    }

    List<SessionEvent> read() throws IOException {
        return read(file);
    }

    /** @throws IOException for an event we do not know. Skipping it would lead to a different conversation. */
    static List<SessionEvent> read(Path file) throws IOException {
        List<SessionEvent> events = new ArrayList<>();
        if (!Files.exists(file)) return events;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.isBlank()) continue;
            try {
                events.add(JSON.readValue(line, SessionEvent.class));
            } catch (JsonParseException e) {
                System.err.println("Skipped a broken line in " + file); // what a crash left behind
            }
        }
        return events;
    }

    @Override
    public void close() throws IOException {
        lock.close();
    }
}
