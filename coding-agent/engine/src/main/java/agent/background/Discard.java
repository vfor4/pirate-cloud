package agent.background;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;

/** Deletes the working copy and the branch of a task that is over. The report stays. */
public final class Discard {

    /** Somebody has to say yes first. The message says what would be lost. */
    public static final class NeedsConfirmation extends IOException {
        NeedsConfirmation(String message) {
            super(message);
        }
    }

    private Discard() {}

    /** @param confirmed true only if the user has just agreed. Nothing in this program decides that by itself. */
    public static void run(Path home, String id, boolean confirmed) throws IOException, InterruptedException {
        var store = new TaskStore(home);
        BackgroundTask task = store.load(id);
        if (!task.isOver()) throw new IOException("This task is not over yet. Cancel it first.");
        if (task.base() == null) {
            store.save(task.withoutWorktree(BackgroundTask.State.CANCELLED, "Discarded."));
            return;
        }
        Git git = Git.open(Path.of(task.project()), home.resolve("background").resolve("no-hooks"));
        var worktree = new Git.Worktree(store.worktree(id), Path.of(task.gitData()), task.branch(), task.base());
        if (!confirmed) {
            throw new NeedsConfirmation("This deletes the branch " + task.branch() + " and its working copy "
                    + store.worktree(id) + (git.isMerged(task.branch())
                    ? ". Everything on the branch is also in your current branch."
                    : ". THE BRANCH IS NOT MERGED, so its changes would be lost.") + uncommitted(git, worktree));
        }
        delete(worktree.folder()); // first ourselves: git gives up at links that Linux made
        git.remove(worktree);
        delete(store.folder(id).resolve("home"));
        delete(store.folder(id).resolve("control"));
        store.save(task.withoutWorktree(BackgroundTask.State.CANCELLED, "Discarded. " + task.note()));
    }

    private static String uncommitted(Git git, Git.Worktree worktree) throws InterruptedException {
        if (!Files.isDirectory(worktree.folder())) return "";
        try {
            return git.hasUncommittedWork(worktree) ? " The working copy also has changes that are not committed." : "";
        } catch (IOException e) {
            return " Its working copy could not be checked for more changes: " + e.getMessage();
        }
    }

    /** Never follows a link, so it cannot leave the folder. */
    private static void delete(Path folder) throws IOException {
        if (!Files.exists(folder)) return;
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            /** For Java, a Windows junction is a folder, but what is behind it can be anywhere. Only the link goes. */
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) throws IOException {
                if (!attributes.isOther()) return FileVisitResult.CONTINUE;
                Files.delete(dir);
                return FileVisitResult.SKIP_SUBTREE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                // Windows does not delete files that are read-only. Not for links, that would change their target.
                if (attributes.isRegularFile()) file.toFile().setWritable(true);
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
                Files.delete(file); // a link that cannot be read can still be deleted
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
