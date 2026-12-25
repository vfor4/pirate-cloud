package agent.session;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Finds old sessions. Each one is a folder with its transcript and the copies of changed files. */
public final class SessionStore {

    /** @param title the first request */
    public record Entry(String id, String title) {}

    private static final int MAX_ENTRIES = 30;

    private final Path folder;

    public SessionStore(Path home) {
        this.folder = home.resolve("sessions");
    }

    /** The folder of one session. The id may come from outside, so it must not lead anywhere else. */
    public Path folder(String id) {
        if (!id.matches("[A-Za-z0-9-]{1,80}")) throw new IllegalArgumentException("Not a session id: " + id);
        return folder.resolve(id);
    }

    public boolean exists(String id) {
        return Files.exists(folder(id).resolve(Transcript.FILE));
    }

    /** The sessions of this project, newest first. */
    public List<Entry> list(Path workspace) throws IOException {
        List<Entry> result = new ArrayList<>();
        if (!Files.isDirectory(folder)) return result;
        List<Path> folders;
        try (var children = Files.list(folder)) {
            // The id starts with the time, so sorting by name is sorting by age.
            folders = children.sorted(Comparator.comparing((Path path) -> path.getFileName().toString()).reversed())
                    .toList();
        }
        for (Path session : folders) {
            if (result.size() == MAX_ENTRIES) break;
            Path file = session.resolve(Transcript.FILE);
            if (!Files.isRegularFile(file)) continue;
            String title = title(file, workspace.toString());
            if (title != null) result.add(new Entry(session.getFileName().toString(), title));
        }
        return result;
    }

    /** Null if it belongs to another project or nothing was asked yet. */
    private static String title(Path file, String workspace) {
        try {
            boolean ours = false;
            for (SessionEvent event : Transcript.read(file)) {
                if (event instanceof SessionEvent.Opened opened) ours = opened.workspace().equals(workspace);
                if (!ours) return null;
                if (event instanceof SessionEvent.TurnStarted(String text)) {
                    String line = text.strip().lines().findFirst().orElse("");
                    return line.length() <= 80 ? line : line.substring(0, 80) + "...";
                }
            }
        } catch (IOException e) {
            System.err.println("Cannot read " + file + ": " + e);
        }
        return null;
    }
}
