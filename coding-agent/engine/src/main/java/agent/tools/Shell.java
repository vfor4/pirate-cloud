package agent.tools;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** Runs one bash command and makes sure that nothing of it keeps running afterwards. */
public final class Shell {

    private static final boolean WINDOWS = File.separatorChar == '\\';

    /**
     * Killing only the child processes that Java can see is not enough. In Git Bash the process in the middle is
     * often already gone, and then Java no longer knows that the rest belongs to us. So the command gets its own
     * process group ("set -m"), and at the end the whole group is killed.
     */
    private static final String WRAPPER = """
            set -m
            "$BASH" "$1" <"$3" &
            exec 2>/dev/null
            echo $! > "$2"
            wait $!
            code=$?
            kill -9 -- -$!
            exit $code
            """;

    /**
     * On Windows, prints the Windows process ids of the group. A kill from Git Bash does not reach what a Windows
     * program has started itself, so Java has to do that part. Elsewhere it kills the group directly.
     */
    private static final String STOP_GROUP = """
            [ -r /proc/self/winpid ] || exec kill -9 -- "-$1"
            for p in /proc/[0-9]*; do
              read -r group < "$p/pgid" && [ "$group" = "$1" ] && read -r id < "$p/winpid" && echo "$id"
            done 2>/dev/null
            """;

    public record Result(String output, int exitCode, boolean timedOut) {}

    private final Path bash;

    public Shell(Path bash) {
        this.bash = bash;
    }

    /**
     * Never takes bash from PATH on Windows: that one is usually WSL, a different system with other paths and tools.
     * AGENT_BASH can name another location.
     */
    public static Optional<Path> findBash() {
        List<Path> places = new ArrayList<>();
        if (System.getenv("AGENT_BASH") != null) places.add(Path.of(System.getenv("AGENT_BASH")));
        if (WINDOWS) {
            // git.exe is in Git\cmd, bash.exe in Git\bin
            Processes.find("git").ifPresent(git -> places.add(git.resolveSibling("../bin/bash.exe").normalize()));
            for (String variable : List.of("ProgramFiles", "LocalAppData")) {
                String folder = System.getenv(variable);
                if (folder == null) continue;
                places.add(Path.of(folder, "Git", "bin", "bash.exe"));
                places.add(Path.of(folder, "Programs", "Git", "bin", "bash.exe"));
            }
        } else {
            places.addAll(List.of(Path.of("/bin/bash"), Path.of("/usr/bin/bash")));
            Processes.find("bash").ifPresent(places::add);
        }
        return places.stream().filter(Files::isRegularFile).findFirst();
    }

    public Result run(String command, Path folder, Duration timeout) throws IOException, InterruptedException {
        return run(command, "", folder, timeout);
    }

    /** @param stdin text for the command to read */
    public Result run(String command, String stdin, Path folder, Duration timeout)
            throws IOException, InterruptedException {
        Path temp = Files.createTempDirectory("agent-command");
        try {
            // Files instead of arguments, because Java cannot pass quotes safely to a program on Windows.
            Path script = Files.writeString(temp.resolve("command.sh"), command + "\n");
            Path wrapper = Files.writeString(temp.resolve("wrapper.sh"), WRAPPER);
            Path input = Files.writeString(temp.resolve("stdin"), stdin);
            Path groupFile = temp.resolve("group");
            var builder = new ProcessBuilder(
                    bash.toString(), wrapper.toString(), script.toString(), groupFile.toString(),
                    input.toString());
            builder.directory(folder.toFile()).redirectErrorStream(true);
            Processes.removeApiKey(builder);
            // Otherwise git may wait for a key press or a password that never comes.
            builder.environment().putAll(Map.of("GIT_PAGER", "cat", "PAGER", "cat", "GIT_TERMINAL_PROMPT", "0"));

            Process process = builder.start();
            process.getOutputStream().close();
            var output = new OutputBuffer();
            Thread reader = Thread.ofPlatform().daemon().start(() -> copy(process.getInputStream(), output));
            boolean finished = false;
            try {
                finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } finally {
                if (!finished) stop(process, groupFile, temp); // time limit or cancel
            }
            // A program that detached itself may keep the pipe open forever, so do not wait for its end.
            reader.join(Duration.ofSeconds(1));
            return new Result(output.text(), finished ? process.exitValue() : -1, !finished);
        } finally {
            delete(temp);
        }
    }

    private static void copy(InputStream in, OutputBuffer output) {
        byte[] buffer = new byte[8192];
        try {
            for (int n; (n = in.read(buffer)) >= 0; ) output.add(buffer, n);
        } catch (IOException e) {
            // The process was killed. What arrived so far is all there is.
        }
    }

    /** Runs in its own thread: a second cancel must not interrupt the cleaning up. */
    private void stop(Process process, Path groupFile, Path temp) {
        Thread cleaner = Thread.ofPlatform().start(() -> {
            List<ProcessHandle> victims = new ArrayList<>(process.descendants().toList());
            try {
                Path script = Files.writeString(temp.resolve("stop.sh"), STOP_GROUP);
                String group = Files.readString(groupFile).strip();
                Process lister = new ProcessBuilder(bash.toString(), script.toString(), group).start();
                String ids = new String(lister.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
                ids.lines().map(Long::parseLong).flatMap(id -> ProcessHandle.of(id).stream()).forEach(member -> {
                    victims.addAll(member.descendants().toList());
                    member.destroyForcibly();
                });
                process.waitFor(2, TimeUnit.SECONDS); // lets the wrapper kill what is left of the group
            } catch (IOException | InterruptedException | NumberFormatException e) {
                // The command was stopped before it really started. Killing the children is enough then.
            }
            victims.forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        });
        boolean interrupted = false;
        while (true) {
            try {
                cleaner.join();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private static void delete(Path folder) {
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : files.toList()) Files.deleteIfExists(file);
            Files.deleteIfExists(folder);
        } catch (IOException e) {
            // Only a few small files in the temp folder.
        }
    }
}
