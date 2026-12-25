package agent.tools;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Runs helper programs such as git and ripgrep. */
public final class Processes {

    private static final boolean WINDOWS = File.separatorChar == '\\';

    /** @param complete false if the program was stopped because of the time limit or too much output */
    public record Result(int exitCode, String out, String err, boolean complete) {}

    private Processes() {}

    /**
     * Finds a program in PATH and returns its full path. We never start a program by its bare name: Windows would
     * also look into the current folder, so a project could ship its own "git.exe" and get it executed.
     */
    public static Optional<Path> find(String name) {
        String path = System.getenv("PATH");
        if (path == null) return Optional.empty();
        for (String folder : path.split(File.pathSeparator)) {
            try {
                Path file = Path.of(folder.replace("\"", ""), WINDOWS ? name + ".exe" : name);
                if (file.isAbsolute() && Files.isRegularFile(file) && Files.isExecutable(file)) {
                    return Optional.of(file);
                }
            } catch (RuntimeException ignored) {
                // a broken PATH entry
            }
        }
        return Optional.empty();
    }

    /** Programs started by the agent have no business knowing the key. */
    public static void removeApiKey(ProcessBuilder builder) {
        builder.environment().keySet().removeIf(name -> name.toUpperCase(Locale.ROOT).startsWith("ANTHROPIC_"));
    }

    /** @param stdin text for the program. Anything from the model goes here: Java cannot quote it safely on Windows. */
    public static Result run(List<String> command, String stdin, Path folder, Duration timeout, int maxBytes)
            throws IOException, InterruptedException {
        var builder = new ProcessBuilder(command).directory(folder.toFile());
        removeApiKey(builder);
        Process process = builder.start();
        try {
            // Both streams must be read at the same time. If one pipe fills up, the program hangs.
            var out = read(process.getInputStream(), maxBytes, process);
            var err = read(process.getErrorStream(), 100_000, process);
            try (var in = process.getOutputStream()) {
                in.write(stdin.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                // The program ended without reading its input. Its exit code and error text tell more.
            }
            boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) killTree(process);
            Output stdout = out.get();
            return new Result(finished ? process.exitValue() : -1, stdout.text(), err.get().text(),
                    finished && !stdout.cut());
        } catch (ExecutionException e) {
            throw new IOException("Cannot read the output of " + command.getFirst(), e.getCause());
        } finally {
            killTree(process);
        }
    }

    /** Does something in another thread and waits for it, even if this thread is interrupted meanwhile. */
    static void uninterruptibly(Runnable action) {
        Thread thread = Thread.ofPlatform().start(action);
        boolean interrupted = false;
        while (true) {
            try {
                thread.join();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private record Output(String text, boolean cut) {}

    private static FutureTask<Output> read(InputStream in, int maxBytes, Process process) {
        var task = new FutureTask<>(() -> {
            var bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            try (in) {
                for (int n; (n = in.read(buffer)) >= 0; ) {
                    bytes.write(buffer, 0, Math.min(n, maxBytes - bytes.size()));
                    if (bytes.size() >= maxBytes) {
                        killTree(process);
                        return new Output(bytes.toString(StandardCharsets.UTF_8), true);
                    }
                }
            } catch (IOException e) {
                if (process.isAlive()) throw e; // otherwise it was killed, and what we have is all there is
            }
            return new Output(bytes.toString(StandardCharsets.UTF_8), false);
        });
        Thread.ofVirtual().start(task);
        return task;
    }

    private static void killTree(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }
}
