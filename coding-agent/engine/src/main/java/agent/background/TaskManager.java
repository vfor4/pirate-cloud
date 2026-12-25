package agent.background;

import agent.AgentFactory;
import agent.background.BackgroundTask.State;
import agent.config.Config;
import agent.loop.CancelToken;
import agent.tools.Container;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Takes tasks from the queue and runs them, a few at a time. Every second it looks at the disk, see {@link #tick}.
 *
 * <p>Any number of these can exist, for example one per VS Code window. Only the one that holds the lock file works.
 * The operating system gives the lock back when a program ends, even after a crash, and then the next one takes over.
 */
public final class TaskManager implements AutoCloseable {

    /** After this many starts, the task itself is probably what crashes the program. */
    private static final int MAX_STARTS = 5;
    private static final long DOCKER_CHECK_MILLIS = 15_000;

    /** @param mayCost what this task can still spend at most */
    private record Running(CancelToken cancel, Thread thread, double mayCost) {}

    private final Path home;
    private final TaskStore store;
    private final Ledger ledger;
    private final Schedules schedules;
    private final TaskRunner runner;
    private final Path docker;
    private final Clock clock;
    private final Map<String, Running> running = new HashMap<>(); // guarded by this
    private FileChannel lockFile;
    private boolean closing;
    private String lastProblem = "";
    private long dockerCheckedAt;
    private String dockerImage;
    private String dockerProblem;

    public TaskManager(Path home, Config config, AgentFactory.LlmFactory llms, Path docker, Clock clock) {
        this.home = home;
        this.store = new TaskStore(home);
        Path folder = home.resolve("background");
        this.ledger = new Ledger(folder.resolve("spending.txt"), clock);
        this.schedules = new Schedules(folder.resolve("schedules.json"), store);
        this.runner = new TaskRunner(home, config, llms, store, ledger, docker);
        this.docker = docker;
        this.clock = clock;
    }

    /** Whether this one runs the tasks. */
    public synchronized boolean isActive() {
        return lockFile != null;
    }

    /** One look at everything. Call it about once a second. */
    public synchronized void tick() {
        if (closing) return;
        try {
            if (!isActive() && !takeOver()) return;
            for (var task : running.entrySet()) {
                if (store.isCancelRequested(task.getKey())) task.getValue().cancel().cancel();
            }
            BackgroundSettings settings = BackgroundSettings.load(home);
            schedules.addDueTasks(settings, LocalDateTime.now(clock));
            for (BackgroundTask task : store.list()) {
                if (task.state() == State.QUEUED) startIfPossible(task, settings);
            }
            lastProblem = "";
        } catch (IOException | RuntimeException e) {
            // For example a mistake in the settings. Nothing starts until it is corrected.
            String problem = "Background tasks are waiting: " + e.getMessage();
            if (!problem.equals(lastProblem)) System.err.println(problem);
            lastProblem = problem;
        }
    }

    /** Why nothing starts at the moment, or empty. */
    public synchronized String problem() {
        return lastProblem;
    }

    /** Gets the lock. Then every task that is still marked as running belongs to a program that no longer exists. */
    private boolean takeOver() throws IOException {
        Files.createDirectories(home.resolve("background"));
        FileChannel file = FileChannel.open(home.resolve("background").resolve("manager.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock lock;
        try {
            lock = file.tryLock();
        } catch (OverlappingFileLockException e) {
            lock = null;
        }
        if (lock == null) {
            file.close();
            return false;
        }
        lockFile = file;
        for (BackgroundTask task : store.list()) {
            // It keeps its working copy and its transcript, so when its turn comes, it goes on where it was.
            if (task.state() == State.RUNNING) store.save(task.interrupted());
        }
        return true;
    }

    private void startIfPossible(BackgroundTask task, BackgroundSettings settings) throws IOException {
        if (store.isCancelRequested(task.id())) {
            store.save(task.over(State.CANCELLED, ledger.ofTask(task.id()), "Cancelled by you while it was waiting."));
            return;
        }
        if (task.starts() >= MAX_STARTS) {
            store.save(task.over(State.FAILED, ledger.ofTask(task.id()),
                    "The program ended " + MAX_STARTS + " times during this task. Its work is in the working copy."));
            return;
        }
        String reason = reasonToWait(task, settings);
        if (reason == null) start(task, settings);
        else if (!Objects.equals(reason, task.note())) store.save(task.waiting(reason));
    }

    private String reasonToWait(BackgroundTask task, BackgroundSettings settings) throws IOException {
        if (running.size() >= settings.parallel()) return "Waits for a free place.";
        BackgroundSettings.Project project = settings.of(Path.of(task.project()));
        double today = ledger.today();
        double promised = running.values().stream().mapToDouble(Running::mayCost).sum();
        double mayCost = project.maxCostUsd() - ledger.ofTask(task.id());
        if (today + promised + mayCost > settings.maxDailyCostUsd()) {
            // Counted with the most it could cost. So the daily limit holds even if every task uses all of its money.
            return "Waits for the daily limit of $%s: $%.2f spent, $%.2f promised to running tasks, and this one may cost $%.2f."
                    .formatted(settings.maxDailyCostUsd(), today, promised, mayCost);
        }
        String problem = dockerProblem(project.image());
        return problem == null ? null : "Waits. " + problem;
    }

    private String dockerProblem(String image) {
        long now = System.currentTimeMillis();
        if (now - dockerCheckedAt > DOCKER_CHECK_MILLIS || !image.equals(dockerImage)) {
            try {
                dockerProblem = Container.problem(docker, image);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "The check was interrupted.";
            }
            dockerImage = image;
            dockerCheckedAt = System.currentTimeMillis();
        }
        return dockerProblem;
    }

    private void start(BackgroundTask waiting, BackgroundSettings settings) throws IOException {
        BackgroundSettings.Project project = settings.of(Path.of(waiting.project()));
        BackgroundTask task = waiting.running();
        // First on disk, then for real. A crash in between leads to a resume, never to a second start.
        store.save(task);
        var cancel = new CancelToken();
        Thread thread = Thread.ofPlatform().name("task " + task.id()).unstarted(() -> {
            BackgroundTask result = runner.run(task, project, cancel);
            finished(result);
        });
        running.put(task.id(), new Running(cancel, thread, project.maxCostUsd() - ledger.ofTask(task.id())));
        thread.start();
    }

    private synchronized void finished(BackgroundTask task) {
        running.remove(task.id());
        // If we are only closing, the task stays "running" on disk and goes on with the next start.
        if (closing && !store.isCancelRequested(task.id())) return;
        try {
            store.save(task);
        } catch (IOException e) {
            System.err.println("Cannot save the result of task " + task.id() + ": " + e.getMessage());
        }
    }

    /** Stops the work and waits for it. Running tasks go on the next time. */
    @Override
    public void close() throws IOException {
        List<Running> tasks;
        synchronized (this) {
            closing = true;
            tasks = List.copyOf(running.values());
        }
        tasks.forEach(task -> task.cancel().cancel());
        try {
            for (Running task : tasks) task.thread().join(30_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        synchronized (this) {
            if (lockFile != null) lockFile.close();
            lockFile = null;
        }
    }
}
