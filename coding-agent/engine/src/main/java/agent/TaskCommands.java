package agent;

import agent.background.BackgroundTask;
import agent.background.Discard;
import agent.background.TaskManager;
import agent.background.TaskStore;
import agent.config.Config;
import agent.protocol.TaskServer;
import agent.tools.Processes;
import agent.ui.TerminalUi;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Background tasks on the command line. */
final class TaskCommands {

    private static final Set<String> OPTIONS = Set.of(
            "--background", "--run-tasks", "--tasks", "--cancel-task", "--discard-task", "--tasks-protocol");

    private final Path home;
    private final PrintStream out;
    private final PrintStream err;

    TaskCommands(Path home, PrintStream out, PrintStream err) {
        this.home = home;
        this.out = out;
        this.err = err;
    }

    static boolean isOne(String[] args) {
        return List.of(args).stream().anyMatch(OPTIONS::contains);
    }

    static String add(Path home, Path project, String task) throws IOException {
        BackgroundTask added = new TaskStore(home).add(project, task);
        return "Task " + added.id() + " is in the queue. It starts as soon as \"agent --run-tasks\" or VS Code with this "
                + "extension is running.";
    }

    int run(String[] args, PrintStream protocolOut, Charset charset) throws IOException, InterruptedException {
        Path workspace = Path.of("");
        Path config = null;
        String command = null;
        String value = null;
        for (int i = 0; i < args.length; i++) {
            boolean needsValue = !List.of("--run-tasks", "--tasks", "--tasks-protocol").contains(args[i]);
            if (needsValue && i + 1 == args.length) throw new IllegalArgumentException(args[i] + " needs a value");
            switch (args[i]) {
                case "--workspace" -> workspace = Path.of(args[++i]);
                case "--config" -> config = Path.of(args[++i]);
                default -> {
                    if (!OPTIONS.contains(args[i]) || command != null) {
                        throw new IllegalArgumentException("This does not go together: " + String.join(" ", args));
                    }
                    command = args[i];
                    if (needsValue) value = args[++i];
                }
            }
        }
        switch (command) {
            case "--background" -> out.println(add(home, workspace.toRealPath(), value));
            case "--tasks" -> new TaskStore(home).list().forEach(this::print);
            case "--cancel-task" -> {
                new TaskStore(home).requestCancel(value);
                out.println("It stops in a moment.");
            }
            case "--discard-task" -> discard(value, charset);
            case "--run-tasks" -> work(manager(Config.load(config)));
            default -> {
                System.setOut(err); // stdout is only for the protocol
                var requests = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                new TaskServer(requests, protocolOut, home, manager(Config.load(config))).run();
            }
        }
        return 0;
    }

    private TaskManager manager(Config config) {
        return new TaskManager(home, config, AgentFactory.realModels(config), Processes.find("docker").orElse(null),
                Clock.systemDefaultZone());
    }

    private void discard(String id, Charset charset) throws IOException, InterruptedException {
        try {
            Discard.run(home, id, false);
        } catch (Discard.NeedsConfirmation question) {
            out.print(question.getMessage() + "\nDelete it? Type yes: ");
            out.flush();
            String answer = new BufferedReader(new InputStreamReader(System.in, charset)).readLine();
            if (!"yes".equals(answer)) {
                out.println("Nothing was deleted.");
                return;
            }
            Discard.run(home, id, true);
        }
        out.println("Discarded.");
    }

    private void work(TaskManager manager) throws IOException, InterruptedException {
        var stop = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            stop.countDown();
            try {
                stopped.await(35, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        out.println("Working on background tasks. Ctrl+C stops. Unfinished ones go on the next time.");
        List<BackgroundTask> shown = List.of();
        try (manager) {
            do {
                manager.tick();
                List<BackgroundTask> tasks = new TaskStore(home).list();
                for (BackgroundTask task : tasks) if (!shown.contains(task)) print(task);
                shown = tasks;
            } while (!stop.await(1, TimeUnit.SECONDS));
        } finally {
            stopped.countDown();
        }
    }

    private void print(BackgroundTask task) {
        out.printf(Locale.US, "%s  %-12s $%.4f  %s%n", task.id(), task.state().name().toLowerCase(Locale.ROOT).replace('_', ' '),
                task.costUsd(), TerminalUi.clean(task.text()).lines().findFirst().orElse(""));
        if (!task.note().isEmpty()) out.println("    " + TerminalUi.clean(task.note()));
        if (task.isOver() && task.base() != null) {
            var store = new TaskStore(home);
            out.println("    report:   " + store.folder(task.id()).resolve(TaskStore.REPORT));
            out.println("    branch:   " + task.branch());
            out.println("    continue: agent --workspace \"" + store.workspace(task) + "\" --resume " + task.id());
        }
    }
}
