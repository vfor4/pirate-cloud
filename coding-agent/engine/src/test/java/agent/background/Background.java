package agent.background;

import agent.AgentFactory;
import agent.config.Config;
import agent.llm.LlmRequest;
import agent.loop.CancelToken;
import agent.testing.Docker;
import agent.testing.FakeLlmClient;
import agent.tools.Processes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** A small Git repository with a bug, a home folder, and a scripted model. Containers and Git are real. */
final class Background {

    static final String BUG = "echo $(( $1 - $2 ))\n";
    static final String FIXED = "echo $(( $1 + $2 ))\n";
    static final String TEST = "[ \"$(bash add.sh 2 3)\" = 5 ] || { echo \"2 + 3 is not 5\"; exit 1; }\n";

    final Path home;
    final Path project;
    final TaskStore store;
    final Ledger ledger;
    final FakeLlmClient llm = new FakeLlmClient();
    final FakeLlmClient helper = new FakeLlmClient();
    final Map<String, FakeLlmClient> scripts = new ConcurrentHashMap<>();
    Path docker = Docker.program();

    Background(Path temp) throws Exception {
        this(temp, true);
    }

    Background(Path temp, boolean needsDocker) throws Exception {
        if (needsDocker) Docker.assumeRunning();
        home = Files.createDirectories(temp.resolve("home")).toRealPath();
        project = Files.createDirectories(temp.resolve("project")).toRealPath();
        store = new TaskStore(home);
        ledger = new Ledger(home.resolve("background").resolve("spending.txt"), Clock.systemDefaultZone());
        settings(Map.of());
        write("add.sh", BUG);
        write("test.sh", TEST);
        write(".gitignore", "out/\n");
        git("init", "--quiet", "--initial-branch=main");
        git("config", "user.name", "Me");
        git("config", "user.email", "me@localhost");
        git("add", "--all");
        git("commit", "--quiet", "-m", "start");
    }

    /** @param changes replaces some of the settings of the project */
    void settings(Map<String, ?> changes) throws IOException {
        settings(changes, Map.of());
    }

    /** @param general for example how many run at once */
    void settings(Map<String, ?> changes, Map<String, ?> general) throws IOException {
        var project = new java.util.HashMap<String, Object>(Map.of("image", Docker.SETTINGS.image(), "memoryMb", 512,
                "test", "bash test.sh"));
        project.putAll(changes);
        var all = new java.util.HashMap<String, Object>(general);
        all.put("defaults", project);
        Files.writeString(home.resolve("background.json"), FakeLlmClient.JSON.writeValueAsString(all));
    }

    void write(String path, String text) throws IOException {
        Path file = project.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    String git(String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of(Processes.find("git").orElseThrow().toString()));
        command.addAll(List.of(arguments));
        var result = Processes.run(command, "", project, Duration.ofSeconds(30), 1_000_000);
        if (result.exitCode() != 0) throw new AssertionError("git " + command + ": " + result.err());
        return result.out().strip();
    }

    TaskRunner runner() throws IOException {
        return new TaskRunner(home, Config.load(null), models(), store, ledger, docker);
    }

    TaskManager manager() throws IOException {
        return new TaskManager(home, Config.load(null), models(), docker, Clock.systemDefaultZone());
    }

    private AgentFactory.LlmFactory models() throws IOException {
        String small = Config.load(null).models().small();
        return (model, tracer) -> model.equals(small) ? helper : (request, listener, cancel) ->
                modelFor(request).stream(request, listener, cancel);
    }

    /** Two agents at the same time need two scripts. The text of the task says which one is asking. */
    private FakeLlmClient modelFor(LlmRequest request) {
        String start = request.messages().stream().limit(3).toList().toString();
        return scripts.entrySet().stream().filter(entry -> start.contains(entry.getKey())).map(Map.Entry::getValue)
                .findFirst().orElse(llm);
    }

    /** Runs one task to its end, without a queue. */
    BackgroundTask run(String text) throws Exception {
        return run(text, new CancelToken());
    }

    BackgroundTask run(String text, CancelToken cancel) throws Exception {
        BackgroundTask task = store.add(project, text).running();
        store.save(task);
        task = runner().run(task, BackgroundSettings.load(home).of(project), cancel);
        if (!task.note().isEmpty()) System.out.println("The task ended with: " + task.note());
        return task;
    }

    Path worktree(BackgroundTask task) {
        return store.worktree(task.id());
    }

    String report(BackgroundTask task) throws IOException {
        return Files.readString(store.folder(task.id()).resolve(TaskStore.REPORT));
    }

    /** The result of the model's tool call number {@code index}, one call per step. */
    String result(int index) {
        return llm.lastMessageOfRequest(index + 1).toString();
    }
}
