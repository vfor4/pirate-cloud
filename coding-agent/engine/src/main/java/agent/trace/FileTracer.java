package agent.trace;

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

    private final Path file;
    private boolean failed;

    public FileTracer(Path file) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        this.file = file;
    }

    @Override
    public synchronized void record(TraceEntry entry) {
        if (failed) return;
        try {
            ObjectNode line = JSON.createObjectNode().put("time", Instant.now().toString());
            line.setAll((ObjectNode) JSON.valueToTree(entry));
            Files.writeString(file, JSON.writeValueAsString(line) + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException e) {
            failed = true; // say it once instead of on every step
            System.err.println("Tracing stopped, cannot write " + file + ": " + e);
        }
    }
}
