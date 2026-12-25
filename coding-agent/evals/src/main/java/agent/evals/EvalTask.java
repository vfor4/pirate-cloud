package agent.evals;

import agent.tools.Container;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * One coding task: a folder with {@code task.txt}, the {@code project}, and the {@code hidden} test. The agent works
 * on a copy of the project and never sees that the hidden test exists.
 */
public record EvalTask(String name, String text, Path folder) {

    /** @param output of the hidden test, to understand a failure */
    public record Verdict(boolean passed, String output) {}

    private static final int TIMEOUT_SECONDS = 60;
    private static final String TEST_CLASS = "HiddenTest";

    public static List<EvalTask> loadAll(Path folder) throws IOException {
        List<EvalTask> tasks = new ArrayList<>();
        try (var folders = Files.list(folder)) {
            for (Path task : folders.filter(Files::isDirectory).sorted().toList()) {
                tasks.add(new EvalTask(task.getFileName().toString(),
                        Files.readString(task.resolve("task.txt")).strip(), task));
            }
        }
        return tasks;
    }

    /** What the agent is asked. In a container, all commands are allowed. */
    public String prompt(boolean inContainer) {
        return text + (inContainer
                ? "\n\nYou can run the tests with this command: bash test.sh."
                : "\n\nYou can run the tests with exactly this command: bash test.sh. Other commands are not allowed.")
                + " Nobody is there to answer questions.";
    }

    public void copyProject(Path target) throws IOException {
        copy(folder.resolve("project"), target);
    }

    /** Runs the hidden test on a copy of what the agent left behind. The agent's own test.sh plays no role. */
    public Verdict judge(Path project, Path work) throws IOException, InterruptedException {
        prepare(project, work);
        List<String> sources;
        try (var files = Files.list(work)) {
            sources = files.map(file -> file.getFileName().toString()).filter(name -> name.endsWith(".java")).toList();
        }
        List<String> compile = new ArrayList<>(List.of(tool("javac"), "-encoding", "UTF-8", "-d", "judged"));
        compile.addAll(sources);
        Verdict compiled = run(work, compile);
        return compiled.passed() ? run(work, List.of(tool("java"), "-cp", "judged", TEST_CLASS)) : compiled;
    }

    /** The same test, but the code of the agent never runs on this computer. */
    public Verdict judge(Path project, Path work, Container container) throws IOException, InterruptedException {
        prepare(project, work);
        var result = container.run("javac -encoding UTF-8 -d judged *.java && java -cp judged " + TEST_CLASS, work,
                Duration.ofSeconds(TIMEOUT_SECONDS));
        return new Verdict(result.exitCode() == 0, result.timedOut() ? result.output() + "\n(too slow)" : result.output());
    }

    private void prepare(Path project, Path work) throws IOException {
        copy(project, work);
        copy(folder.resolve("hidden"), work); // last, so that nothing can replace the hidden test
    }

    private static Verdict run(Path folder, List<String> command) throws IOException, InterruptedException {
        Path log = folder.resolve("judge.txt");
        var builder = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        builder.environment().keySet().removeIf(name -> name.startsWith("ANTHROPIC_")); // the model wrote this code
        Process process = builder.start();
        process.getOutputStream().close();
        boolean ended = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (!ended) process.destroyForcibly().waitFor();
        String output = new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
        return new Verdict(ended && process.exitValue() == 0, ended ? output : output + "\n(too slow)");
    }

    private static String tool(String name) {
        return Path.of(System.getProperty("java.home"), "bin", name).toString();
    }

    static void copy(Path from, Path to) throws IOException {
        try (var files = Files.walk(from)) {
            files.filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)).forEach(file -> {
                Path relative = from.relativize(file);
                if (relative.startsWith("out") || relative.toString().contains(File.separator + ".git" + File.separator)) {
                    return;
                }
                try {
                    Path target = to.resolve(relative);
                    Files.createDirectories(target.getParent());
                    Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }
}
