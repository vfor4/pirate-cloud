package agent.tools;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Runs commands in Docker instead of on this computer. A command sees one folder of yours, the workspace. It has no
 * network, no rights and no secrets, and it can only use a limited part of the computer.
 *
 * <p>Every command gets a fresh container. So when the container is gone, everything the command started is gone.
 */
public final class Container implements CommandRunner {

    /**
     * @param image must already be on this computer and contain bash
     * @param cpus how many processors a command can use at most
     */
    public record Settings(String image, double cpus, int memoryMb) {}

    static final String WORK = "/work";
    private static final String HOME = "/home/agent";
    private static final int MAX_PROCESSES = 512;
    private static final Duration DOCKER_LIMIT = Duration.ofSeconds(30);

    private final Path docker;
    private final Settings settings;
    private final String label;
    private final Path workspace;
    private final Path home;
    private final Path control;
    private final boolean network;

    /**
     * @param label marks all containers of one job, so that {@link #removeAll} finds them
     * @param workspace the only folder with your files that a command can see
     * @param scratch a folder of this job for the home folder of the commands and for small helper files
     */
    public Container(Path docker, Settings settings, String label, Path workspace, Path scratch) throws IOException {
        this(docker, settings, label, workspace.toRealPath(), Files.createDirectories(scratch.resolve("home")).toRealPath(),
                Files.createDirectories(scratch.resolve("control")).toRealPath(), false);
        // A user of its own without any rights. On Linux it needs our id, or we could not change its files.
        String user = userId();
        Files.writeString(control.resolve("passwd"), "agent:x:" + user + "::" + HOME + ":/bin/bash\n");
        Files.writeString(control.resolve("no-git"), "");
    }

    private Container(
            Path docker, Settings settings, String label, Path workspace, Path home, Path control, boolean network) {
        this.docker = docker;
        this.settings = settings;
        this.label = label;
        this.workspace = workspace;
        this.home = home;
        this.control = control;
        this.network = network;
    }

    /** The same place, but with access to the network. Only for the setup step, before the agent starts. */
    public Container withNetwork() {
        return new Container(docker, settings, label, workspace, home, control, true);
    }

    /** Why no container can run right now, or null if everything is fine. */
    public static String problem(Path docker, String image) throws InterruptedException {
        if (docker == null) return "Docker is not installed.";
        try {
            var found = docker(docker, "image", "inspect", "--format", "{{.Os}}", image);
            if (found.exitCode() != 0) {
                // Docker Desktop sleeps when nobody uses it. The first question can wake it up and still go wrong.
                Thread.sleep(3_000);
                found = docker(docker, "image", "inspect", "--format", "{{.Os}}", image);
            }
            if (found.exitCode() == 0) {
                return found.out().strip().equals("linux") ? null : "The image " + image + " is not for Linux.";
            }
            return docker(docker, "version").exitCode() != 0
                    ? "Docker is not running."
                    : "The image is not on this computer. Run: docker pull " + image;
        } catch (IOException e) {
            return "Docker does not answer: " + e.getMessage();
        }
    }

    /** Stops what is left of a job, for example after a crash of this program. */
    public static void removeAll(Path docker, String label) throws IOException, InterruptedException {
        String ids = docker(docker, "ps", "--all", "--quiet", "--filter", "label=" + label).out();
        for (String id : ids.lines().filter(line -> !line.isBlank()).toList()) docker(docker, "rm", "--force", id);
    }

    @Override
    public String describe() {
        return """
                - This is a Linux container, a separate computer without any network access. A download will fail, so do \
                not try it another way. What the project needs should already be installed.
                - Only the workspace and your home folder are kept between commands. Use relative paths, because \
                the full paths are different in here.
                - Git does not work in here. Leave all changes in the files, the harness commits them for you.""";
    }

    @Override
    public Result run(String command, Path folder, Duration timeout) throws IOException, InterruptedException {
        String name = "coding-agent-" + UUID.randomUUID();
        // A file and not an argument, because Java cannot pass quotes safely to a program on Windows.
        Path script = Files.writeString(control.resolve(name + ".sh"), command + "\n");
        try {
            var builder = new ProcessBuilder(command(name, script, folder)).redirectErrorStream(true);
            Processes.removeApiKey(builder);
            Process process = builder.start();
            process.getOutputStream().close();
            var output = new OutputBuffer();
            Thread reader = Thread.ofPlatform().daemon().start(() -> output.readAll(process.getInputStream()));
            boolean finished = false;
            try {
                finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } finally {
                if (!finished) stop(process, name); // time limit or cancel
            }
            reader.join(Duration.ofSeconds(2));
            return new Result(output.text(), finished ? process.exitValue() : -1, !finished);
        } finally {
            Files.deleteIfExists(script);
        }
    }

    private List<String> command(String name, Path script, Path folder) throws IOException {
        String place = WORK + "/" + workspace.relativize(folder.toRealPath()).toString().replace('\\', '/');
        List<String> command = new ArrayList<>(List.of(docker.toString(), "run", "--rm", "--init", "--pull", "never",
                "--name", name, "--label", label,
                "--network", network ? "bridge" : "none",
                "--cpus", String.valueOf(settings.cpus()),
                "--memory", settings.memoryMb() + "m", "--memory-swap", settings.memoryMb() + "m",
                "--pids-limit", String.valueOf(MAX_PROCESSES),
                "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
                "--user", userId(), "--env", "HOME=" + HOME));
        // Docker passes on the proxies from its own settings, and their addresses can contain a password.
        if (!network) for (String proxy : List.of("HTTP_PROXY", "HTTPS_PROXY", "FTP_PROXY", "NO_PROXY", "ALL_PROXY")) {
            command.addAll(List.of("--env", proxy + "=", "--env", proxy.toLowerCase() + "="));
        }
        mount(command, workspace, WORK, false);
        mount(command, home, HOME, false);
        mount(command, control, "/agent", true);
        mount(command, control.resolve("passwd"), "/etc/passwd", true);
        // The engine runs git on this computer. A command must not be able to change what git reads there.
        if (Files.exists(workspace.resolve(".git"))) mount(command, control.resolve("no-git"), WORK + "/.git", true);
        // Both kinds of output become one stream in there. Docker sends them separately, and then the order is lost.
        command.addAll(List.of("--workdir", place, "--entrypoint", "bash", settings.image(),
                "-c", "exec bash $0 2>&1", "/agent/" + script.getFileName()));
        return command;
    }

    private static void mount(List<String> command, Path from, String to, boolean readOnly) throws IOException {
        if (from.toString().contains(",")) throw new IOException("Docker cannot use a folder with a comma: " + from);
        command.add("--mount");
        command.add("type=bind,source=" + from + ",target=" + to + (readOnly ? ",readonly" : ""));
    }

    private static String userId() throws IOException {
        Path own = Path.of(System.getProperty("user.home"));
        if (!own.getFileSystem().supportedFileAttributeViews().contains("unix")) return "1000:1000";
        return Files.getAttribute(own, "unix:uid") + ":" + Files.getAttribute(own, "unix:gid");
    }

    /** Runs in its own thread: a second cancel must not interrupt the cleaning up. */
    private void stop(Process process, String name) {
        Processes.uninterruptibly(() -> {
            try {
                // Ending the docker program does not end the container, so it is removed by name. Afterwards once
                // more, because it may just have been starting.
                docker(docker, "rm", "--force", name);
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
                Thread.sleep(300);
                docker(docker, "rm", "--force", name);
            } catch (IOException | InterruptedException e) {
                System.err.println("Could not remove the container " + name + ": " + e);
            }
        });
    }

    private static Processes.Result docker(Path docker, String... arguments) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of(docker.toString()));
        command.addAll(List.of(arguments));
        return Processes.run(command, "", Path.of(System.getProperty("java.io.tmpdir")), DOCKER_LIMIT, 1_000_000);
    }
}
