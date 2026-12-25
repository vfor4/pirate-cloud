package agent.background;

import agent.AgentFactory;
import agent.Unattended;
import agent.background.BackgroundTask.State;
import agent.config.Config;
import agent.llm.PriceTable;
import agent.loop.CancelToken;
import agent.loop.LoopLimits;
import agent.loop.TurnEnd;
import agent.loop.TurnResult;
import agent.permission.Approver;
import agent.permission.Mode;
import agent.session.AgentSession;
import agent.session.SessionStore;
import agent.tools.CommandRunner;
import agent.tools.Container;
import agent.trace.FileTracer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * One task from start to finish: working copy, container, agent, commit, test, report. Read {@link #work} first.
 *
 * <p>The agent only gets to do one of these steps. Everything that you rely on afterwards is done by this class.
 */
final class TaskRunner {

    private static final String LABEL = "coding-agent.task=";

    private final Path home;
    private final Config config;
    private final AgentFactory.LlmFactory llms;
    private final TaskStore store;
    private final Ledger ledger;
    private final Path docker;

    TaskRunner(Path home, Config config, AgentFactory.LlmFactory llms, TaskStore store, Ledger ledger, Path docker) {
        this.home = home;
        this.config = config;
        this.llms = llms;
        this.store = store;
        this.ledger = ledger;
        this.docker = docker;
    }

    /**
     * Works on a task that is already marked as running. Never throws: whatever happens is the result of the task.
     *
     * @param user cancelled if you stop the task
     */
    BackgroundTask run(BackgroundTask task, BackgroundSettings.Project settings, CancelToken user) {
        try {
            return work(task, settings, user);
        } catch (InterruptedException e) {
            return end(task, State.CANCELLED, "Cancelled by you.");
        } catch (IOException | RuntimeException e) {
            return end(task, State.FAILED, e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    private BackgroundTask work(BackgroundTask task, BackgroundSettings.Project settings, CancelToken user)
            throws IOException, InterruptedException {
        String problem = Container.problem(docker, settings.image());
        if (problem != null) throw new IOException("Not started. " + problem); // never run it on this computer instead
        // Each command removes its own container. Only a crash of this program can leave one behind.
        if (task.starts() > 1) Container.removeAll(docker, LABEL + task.id());

        Git git = Git.open(Path.of(task.project()), home.resolve("background").resolve("no-hooks"));
        boolean isNew = task.base() == null;
        Git.Worktree worktree = isNew ? git.addWorktree(store.worktree(task.id()), task.branch()) : worktree(task);
        // The project can be a folder inside the repository. The agent works in the same folder of the copy.
        Path workspace = worktree.folder().resolve(git.repository().relativize(Path.of(task.project()).toRealPath()));
        if (isNew) store.save(task = task.in(worktree, workspace)); // so that it can be resumed or deleted
        if (!Files.isDirectory(workspace)) throw new IOException("The project folder is not in the last commit.");
        var container = new Container(docker, settings.container(), LABEL + task.id(), worktree.folder(),
                store.folder(task.id()));
        Duration stepLimit = Duration.ofMinutes(settings.stepMinutes());

        if (settings.setup() != null && !new SessionStore(home).exists(task.id())) { // not again after a restart
            CommandRunner.Result setup = step(container.withNetwork(), settings.setup(), workspace, stepLimit, user);
            if (setup.exitCode() != 0) throw new IOException("The setup step failed: " + lastLine(setup.output()));
        }

        var stoppedBecause = new AtomicReference<String>();
        TurnResult turn = letTheAgentWork(task, settings, container, workspace, user, stoppedBecause);
        String unfinished = user.isCancelled() ? "Cancelled by you."
                : stoppedBecause.get() != null ? stoppedBecause.get()
                : turn.end() != TurnEnd.COMPLETED ? turn.text() : null;

        // A cancel does not interrupt this, or work could get lost.
        String notCommitted = git.commitAll(worktree, firstLine(task.text()) + (unfinished == null ? "" : " (unfinished)")
                + "\n\nWritten by the coding agent as background task " + task.id() + ".\n");
        CommandRunner.Result test = null;
        if (settings.test() != null && !user.isCancelled()) {
            test = step(container, settings.test(), workspace, stepLimit, user);
        }
        List<Git.Change> changes = git.changes(worktree);
        var facts = new Report.Facts(task, unfinished, notCommitted, turn, changes, settings.test(), test, git.hasUncommittedWork(),
                ledger.ofTask(task.id()), Duration.between(Instant.parse(task.started()), Instant.now()));
        Files.writeString(store.folder(task.id()).resolve(TaskStore.DIFF), git.diff(worktree));
        Files.writeString(store.folder(task.id()).resolve(TaskStore.REPORT), Report.of(facts));
        State state = user.isCancelled() ? State.CANCELLED : unfinished == null ? State.NEEDS_REVIEW : State.FAILED;
        return end(task, state, facts.summary());
    }

    /** Runs a command of yours in the container. A cancel ends it. */
    private static CommandRunner.Result step(
            Container container, String command, Path folder, Duration limit, CancelToken user)
            throws IOException, InterruptedException {
        Thread self = Thread.currentThread();
        try (var ignored = user.onCancel(self::interrupt)) {
            return container.run(command, folder, limit);
        } finally {
            if (user.isCancelled()) Thread.interrupted();
        }
    }

    private TurnResult letTheAgentWork(
            BackgroundTask task, BackgroundSettings.Project settings, Container container, Path workspace,
            CancelToken user, AtomicReference<String> stoppedBecause) throws IOException {
        var turnCancel = new CancelToken();
        Consumer<String> stop = reason -> {
            stoppedBecause.compareAndSet(null, reason);
            turnCancel.cancel();
        };
        var budget = new Budget(settings.maxCostUsd(), ledger.ofTask(task.id()), usd -> ledger.add(task.id(), usd));
        var prices = new PriceTable(config.prices());
        // The guard of the loop stays as a second lock. The budget is the one that is exact.
        Config limited = config.withLimits(
                new LoopLimits(settings.maxSteps(), settings.maxCostUsd(), config.limits().maxSameCall()));
        boolean wasStarted = new SessionStore(home).exists(task.id());
        var setup = new AgentFactory.Setup(limited, workspace, home, Mode.UNATTENDED, List.of(), Approver.NOBODY,
                new ProgressWatch(settings.maxSameFailure(), stop), FileTracer.Listener.NONE, null,
                new Unattended(task.id(), container, Path.of(task.project()), settings.mcpTools(), settings.userHooks()));

        Thread timer = Thread.ofVirtual().start(() -> {
            if (!turnCancel.sleep(Duration.ofMinutes(settings.maxMinutes()))) {
                stop.accept("Stopped after the time limit of " + settings.maxMinutes() + " minutes.");
            }
        });
        try (var ignored = user.onCancel(turnCancel::cancel);
                AgentSession session = AgentFactory.open(setup, (model, tracer) -> budget.guard(
                        llms.connect(model, tracer), model, prices, config.maxOutputTokens()))) {
            return session.runTurn(wasStarted
                    ? "[Message from the harness: the program was restarted while you worked on this task. Look at the "
                            + "current state of the files before you go on. The task is still: " + task.text() + "]"
                    : task.text(), turnCancel);
        } finally {
            timer.interrupt();
        }
    }

    private Git.Worktree worktree(BackgroundTask task) throws IOException {
        Path folder = store.worktree(task.id());
        if (!Files.isDirectory(folder)) throw new IOException("The working copy is gone, so the task cannot go on.");
        return new Git.Worktree(folder, Path.of(task.gitData()), task.branch(), task.base());
    }

    private BackgroundTask end(BackgroundTask task, State state, String note) {
        try {
            // Not "task": the one on disk may already know the working copy.
            return store.load(task.id()).over(state, ledger.ofTask(task.id()), note);
        } catch (IOException e) {
            return task.over(state, task.costUsd(), note);
        }
    }

    private static String firstLine(String text) {
        String line = text.strip().lines().findFirst().orElse("");
        return line.length() <= 70 ? line : line.substring(0, 70) + "...";
    }

    private static String lastLine(String text) {
        return text.strip().lines().reduce((first, second) -> second).orElse("(no output)");
    }
}
