package agent.background;

import agent.tools.Processes;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Git for background tasks. It runs on your computer, in a folder whose content the agent controls. That is dangerous:
 * a Git configuration can name programs to start. So Git gets the folder with its data explicitly and never reads a
 * {@code .git} that lies between the agent's files. Hooks are off.
 */
final class Git {

    /**
     * A second working copy of the repository with a branch of its own.
     *
     * @param data where Git keeps what it knows about this copy. Inside your repository, out of the agent's reach.
     * @param base the commit it started from
     */
    record Worktree(Path folder, Path data, String branch, String base) {}

    /** @param added and removed: lines, or -1 for a file that is not text */
    record Change(String path, int added, int removed) {}

    private static final Duration LIMIT = Duration.ofMinutes(5);

    private final Path program;
    private final Path repository;
    private final Path noHooks;

    /** @param noHooks an empty folder */
    private Git(Path program, Path repository, Path noHooks) {
        this.program = program;
        this.repository = repository;
        this.noHooks = noHooks;
    }

    static Git open(Path folder, Path noHooks) throws IOException, InterruptedException {
        Path program = Processes.find("git").orElseThrow(() -> new IOException("Git is not installed."));
        Files.createDirectories(noHooks);
        var git = new Git(program, folder, noHooks);
        Processes.Result root = git.start(List.of("rev-parse", "--show-toplevel"), folder, "");
        if (root.exitCode() != 0) throw new IOException(folder + " is not a Git repository.");
        return new Git(program, Path.of(root.out().strip()).toRealPath(), noHooks);
    }

    /** The main folder of the repository. */
    Path repository() {
        return repository;
    }

    Worktree addWorktree(Path folder, String branch) throws IOException, InterruptedException {
        if (start(List.of("rev-parse", "--verify", "--quiet", "HEAD"), repository, "").exitCode() != 0) {
            throw new IOException("The repository has no commit yet, so there is nothing to start from.");
        }
        String base = run("rev-parse", "HEAD").strip();
        run("worktree", "add", "--quiet", "-b", branch, folder.toString(), base);
        // Asked now, before the agent can touch anything. From here on, only this answer counts.
        String data = run(List.of("rev-parse", "--absolute-git-dir"), folder, "").strip();
        return new Worktree(folder, Path.of(data), branch, base);
    }

    /**
     * Commits everything the agent left behind, except ignored files.
     *
     * @return what could not be committed, or null
     */
    String commitAll(Worktree worktree, String message) throws IOException, InterruptedException {
        refuseInnerRepositories(worktree.folder());
        // One strange file must not keep the rest out. Windows, for example, cannot read links that Linux made.
        Processes.Result add = start(with(worktree, "add", "--all", "--ignore-errors"), worktree.folder(), "");
        String problem = add.exitCode() == 0 ? null : "Not everything could be committed: " + add.err().strip();
        if (start(with(worktree, "diff", "--cached", "--quiet", "--ignore-submodules=all"), worktree.folder(), "")
                .exitCode() == 0) {
            return problem;
        }
        run(with(worktree, "-c", "user.name=Coding Agent", "-c", "user.email=coding-agent@localhost",
                "commit", "--quiet", "--no-verify", "--file=-"), worktree.folder(), message);
        return problem;
    }

    /** What the branch changes, compared to where it started. */
    List<Change> changes(Worktree worktree) throws IOException, InterruptedException {
        List<Change> changes = new ArrayList<>();
        String lines = run("diff", "--no-ext-diff", "--no-textconv", "--no-renames", "--numstat", "-z",
                worktree.base(), worktree.branch());
        for (String line : lines.split("\0")) {
            String[] parts = line.split("\t", 3);
            if (parts.length == 3) changes.add(new Change(parts[2], lines(parts[0]), lines(parts[1])));
        }
        return changes;
    }

    private static int lines(String number) {
        return number.equals("-") ? -1 : Integer.parseInt(number);
    }

    String diff(Worktree worktree) throws IOException, InterruptedException {
        return run("diff", "--no-ext-diff", "--no-textconv", worktree.base(), worktree.branch());
    }

    boolean hasUncommittedWork() throws IOException, InterruptedException {
        return !run("status", "--porcelain", "--ignore-submodules=all").isBlank();
    }

    /** The same for the working copy of a task, for example after you went on with it yourself. */
    boolean hasUncommittedWork(Worktree worktree) throws IOException, InterruptedException {
        refuseInnerRepositories(worktree.folder());
        return !run(with(worktree, "status", "--porcelain", "--ignore-submodules=all"), worktree.folder(), "").isBlank();
    }

    /** True if everything on the branch is also in the commit you are working on, or if nothing is on it. */
    boolean isMerged(String branch) throws IOException, InterruptedException {
        return start(List.of("merge-base", "--is-ancestor", branch, "HEAD"), repository, "").exitCode() == 0;
    }

    /** Deletes the working copy and the branch. Ask the user first, unless the branch is merged. */
    void remove(Worktree worktree) throws IOException, InterruptedException {
        if (Files.exists(worktree.folder())) run("worktree", "remove", "--force", "--force", worktree.folder().toString());
        run("worktree", "prune");
        if (start(List.of("rev-parse", "--verify", "--quiet", "refs/heads/" + worktree.branch()), repository, "")
                .exitCode() == 0) {
            run("branch", "--quiet", "-D", worktree.branch());
        }
    }

    /**
     * For a repository inside the working copy, Git would start itself again in there and read the configuration that
     * the agent wrote. No option turns that off completely, so we do not go near it.
     */
    private static void refuseInnerRepositories(Path folder) throws IOException {
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            private FileVisitResult check(Path path, boolean goOn) throws IOException {
                boolean inner = path.getFileName().toString().equalsIgnoreCase(".git")
                        && !path.getParent().equals(folder);
                if (inner) {
                    throw new IOException("There is a Git repository inside the working copy, " + folder.relativize(path)
                            + ". For safety, nothing was committed. Look at the folder and remove it.");
                }
                return goOn ? FileVisitResult.CONTINUE : FileVisitResult.SKIP_SUBTREE;
            }

            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) throws IOException {
                return dir.equals(folder) ? FileVisitResult.CONTINUE : check(dir, !attributes.isOther()); // no junctions
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                return check(file, true);
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
                return check(file, true); // for example a link that only makes sense inside the container
            }
        });
    }

    // ---- running it ----

    private static List<String> with(Worktree worktree, String... arguments) {
        List<String> all = new ArrayList<>(List.of("--git-dir=" + worktree.data(), "--work-tree=" + worktree.folder()));
        all.addAll(List.of(arguments));
        return all;
    }

    private String run(String... arguments) throws IOException, InterruptedException {
        return run(List.of(arguments), repository, "");
    }

    private String run(List<String> arguments, Path folder, String stdin) throws IOException, InterruptedException {
        Processes.Result result = start(arguments, folder, stdin);
        if (result.exitCode() != 0) throw new IOException("Git failed: " + result.err().strip());
        if (!result.complete()) throw new IOException("Git gave too much output or took too long.");
        return result.out();
    }

    private Processes.Result start(List<String> arguments, Path folder, String stdin)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of(program.toString(),
                "-c", "core.hooksPath=" + noHooks, "-c", "core.fsmonitor=false", "-c", "commit.gpgSign=false",
                "-c", "gc.auto=0", "-c", "core.quotePath=false", "-c", "core.longPaths=true",
                // The commands run on Linux, and bash fails on Windows line ends.
                "-c", "core.autocrlf=false", "-c", "core.eol=lf"));
        command.addAll(arguments);
        return Processes.run(command, stdin, folder, LIMIT, 20_000_000);
    }
}
