package agent.tools;

import agent.permission.Workspace;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Lists the files of the project without build output and other ignored files. The rules of .gitignore are hard to
 * get right, so we ask a program that knows them: ripgrep, then git. Only if both are missing, we walk the folders
 * ourselves and skip well-known build folders. That last way does not read .gitignore.
 */
public final class ProjectFiles {

    private static final Set<String> SKIPPED_FOLDERS = Set.of(
            ".git", ".gradle", ".idea", ".venv", "__pycache__", "node_modules", "target", "build", "out", "dist");
    private static final int MAX_WALKED_FILES = 50_000;
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private final Workspace workspace;
    private final Optional<Path> ripgrep;
    private final Optional<Path> git;

    public ProjectFiles(Workspace workspace, Optional<Path> ripgrep, Optional<Path> git) {
        this.workspace = workspace;
        this.ripgrep = ripgrep;
        this.git = git;
    }

    /** Looks for ripgrep in the environment variable AGENT_RG and then in PATH. */
    public static ProjectFiles detect(Workspace workspace) {
        Optional<Path> configured =
                Optional.ofNullable(System.getenv("AGENT_RG")).map(Path::of).filter(Files::isRegularFile);
        return new ProjectFiles(workspace, configured.or(() -> Processes.find("rg")), Processes.find("git"));
    }

    /**
     * Never asks git. For a folder where an agent works alone: it can make a repository of its own in there, and git
     * would read that configuration on this computer.
     */
    public ProjectFiles withoutGit() {
        return new ProjectFiles(workspace, ripgrep, Optional.empty());
    }

    Optional<Path> ripgrep() {
        return ripgrep;
    }

    /** All files below {@code folder}, sorted. Links are left out, because they could lead out of the workspace. */
    List<Path> list(Path folder) throws IOException, InterruptedException {
        List<Path> files = new ArrayList<>();
        if (ripgrep.isPresent()) {
            // rg ends with code 1 if there are no files, and prints nothing.
            files = run(folder, ripgrep.get().toString(), "--no-config", "--files", "--hidden", "--no-require-git",
                    "--null", "--glob", "!.git");
        } else if (git.isPresent()) {
            // fsmonitor is a command from the project's own git config. Listing files must not execute it.
            files = run(folder, git.get().toString(), "-c", "core.fsmonitor=false", "ls-files", "-z", "--cached",
                    "--others", "--exclude-standard");
        }
        if (files.isEmpty()) files = walk(folder);

        Map<Path, Boolean> safeFolders = new HashMap<>(); // checking each folder once is much faster than each file
        return files.stream()
                .filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                .filter(file -> safeFolders.computeIfAbsent(file.getParent(), workspace::contains))
                .distinct()
                .sorted()
                .toList();
    }

    private static List<Path> run(Path folder, String... command) throws IOException, InterruptedException {
        Processes.Result result = Processes.run(List.of(command), "", folder, TIMEOUT, 50_000_000);
        if (result.exitCode() != 0) return List.of();
        List<Path> files = new ArrayList<>();
        for (String name : result.out().split("\0")) {
            if (!name.isEmpty()) files.add(folder.resolve(name));
        }
        return files;
    }

    private static List<Path> walk(Path folder) throws IOException {
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                boolean skip = !dir.equals(folder) && SKIPPED_FOLDERS.contains(dir.getFileName().toString());
                return skip ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                files.add(file);
                boolean stop = files.size() >= MAX_WALKED_FILES || Thread.currentThread().isInterrupted();
                return stop ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE; // one unreadable folder must not hide all the others
            }
        });
        return files;
    }
}
