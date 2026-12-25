package agent.background;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The tasks on disk: one folder per task, with its state, its working copy and its report. The queue is simply all
 * tasks that are still waiting. So nothing is lost if the program ends.
 *
 * <p>Several programs can look at these files at the same time, for example two VS Code windows. Only the one that
 * holds the lock of {@link TaskManager} runs tasks.
 */
public final class TaskStore {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String STATE = "task.json";
    private static final String CANCEL = "cancel";
    public static final String REPORT = "report.md";
    public static final String DIFF = "changes.diff";

    private final Path folder;

    public TaskStore(Path home) {
        this.folder = home.resolve("background").resolve("tasks");
    }

    /** Puts a new task into the queue. */
    public BackgroundTask add(Path project, String text) throws IOException {
        if (text.isBlank()) throw new IOException("The task is empty.");
        while (true) {
            String id = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
                    + "-" + Integer.toString(ThreadLocalRandom.current().nextInt(36 * 36, 36 * 36 * 36), 36);
            Optional<BackgroundTask> task = add(id, project, text.strip(), null, "");
            if (task.isPresent()) return task.get();
        }
    }

    /**
     * Empty if a task with this id was ever added. Creating a folder either works or fails, also if two programs try
     * it at once, so this cannot happen twice.
     */
    Optional<BackgroundTask> add(String id, Path project, String text, String schedule, String note) throws IOException {
        Files.createDirectories(folder);
        try {
            Files.createDirectory(folder(id));
        } catch (FileAlreadyExistsException e) {
            return Optional.empty();
        }
        var task = BackgroundTask.create(id, project.toRealPath(), text, schedule, note);
        save(task);
        return Optional.of(task);
    }

    /** The id may come from outside, so it must not lead anywhere else. */
    public Path folder(String id) {
        if (!id.matches("[A-Za-z0-9][A-Za-z0-9-]{0,79}")) throw new IllegalArgumentException("Not a task id: " + id);
        return folder.resolve(id);
    }

    public Path worktree(String id) {
        return folder(id).resolve("worktree");
    }

    /** Where to go on with this task by hand: the project inside its working copy. */
    public Path workspace(BackgroundTask task) {
        return Path.of(task.folder());
    }

    /** Writes a new file and then swaps it in, so that a crash cannot leave half a file behind. */
    void save(BackgroundTask task) throws IOException {
        Path file = folder(task.id()).resolve(STATE);
        Path fresh = file.resolveSibling(STATE + ".new");
        Files.writeString(fresh, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(task));
        for (int attempt = 1; ; attempt++) {
            try {
                Files.move(fresh, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (IOException e) {
                if (attempt == 10) throw e;
                pause(); // Windows refuses while another program is just reading the old file
            }
        }
    }

    public BackgroundTask load(String id) throws IOException {
        Path file = folder(id).resolve(STATE);
        if (!Files.exists(file)) throw new IOException("There is no task " + id + ".");
        for (int attempt = 1; ; attempt++) {
            try {
                return JSON.readValue(Files.readString(file), BackgroundTask.class);
            } catch (IOException e) {
                if (attempt == 10) throw e;
                pause();
            }
        }
    }

    private static void pause() {
        try {
            Thread.sleep(20);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Oldest first, so the list is also the order of the queue. */
    public List<BackgroundTask> list() throws IOException {
        List<BackgroundTask> tasks = new ArrayList<>();
        if (!Files.isDirectory(folder)) return tasks;
        List<Path> folders;
        try (var children = Files.list(folder)) {
            folders = children.filter(child -> Files.exists(child.resolve(STATE))).toList();
        }
        for (Path child : folders) {
            try {
                tasks.add(load(child.getFileName().toString()));
            } catch (IOException e) {
                System.err.println("Cannot read the task in " + child + ": " + e.getMessage()); // the others still count
            }
        }
        tasks.sort(Comparator.comparing(BackgroundTask::created));
        return tasks;
    }

    /** Whoever runs the task will notice. */
    public void requestCancel(String id) throws IOException {
        if (load(id).isOver()) throw new IOException("This task is already over.");
        Files.writeString(folder(id).resolve(CANCEL), "", StandardOpenOption.CREATE);
    }

    boolean isCancelRequested(String id) {
        return Files.exists(folder(id).resolve(CANCEL));
    }
}
