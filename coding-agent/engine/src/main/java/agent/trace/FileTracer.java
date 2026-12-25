package agent.trace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;

/** Appends one JSON object per line. The file holds your source code and prompts, so treat it as private. */
public final class FileTracer implements Tracer {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Hears about each entry after it was written. */
    public interface Listener {
        void added(int number, TraceEntry entry);

        Listener NONE = (number, entry) -> {};
    }

    private final Path file;
    private final Listener listener;
    private int count;
    private boolean failed;

    public FileTracer(Path file, Listener listener) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        this.file = file;
        this.listener = listener;
        if (!Files.exists(file)) return;
        try (var lines = Files.lines(file)) {
            count = (int) lines.count(); // a resumed session goes on in the same file
        }
    }

    /** One entry as JSON. Read from disk, because all requests of a long session would not fit well into memory. */
    public static JsonNode read(Path file, int number) throws IOException {
        try (var lines = Files.lines(file)) {
            String line = lines.skip(number).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("There is no step " + number + "."));
            return JSON.readTree(line);
        }
    }

    @Override
    public void record(TraceEntry entry) {
        record(entry, null);
    }

    /** Writes into the same file, but marks each entry with the name of a subagent. */
    public Tracer forAgent(String name) {
        return entry -> record(entry, name);
    }

    private synchronized void record(TraceEntry entry, String agent) {
        if (failed) return;
        try {
            ObjectNode line = JSON.createObjectNode().put("time", Instant.now().toString());
            if (agent != null) line.put("agent", agent);
            line.setAll((ObjectNode) JSON.valueToTree(entry));
            Files.writeString(file, JSON.writeValueAsString(line) + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            listener.added(count++, entry);
        } catch (IOException | RuntimeException e) {
            failed = true; // say it once instead of on every step
            System.err.println("Tracing stopped, cannot write " + file + ": " + e);
        }
    }
}
