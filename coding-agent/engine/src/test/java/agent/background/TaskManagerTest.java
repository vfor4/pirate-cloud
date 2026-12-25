package agent.background;

import static agent.testing.FakeLlmClient.call;
import static org.junit.jupiter.api.Assertions.*;

import agent.background.BackgroundTask.State;
import agent.message.Block;
import agent.testing.FakeLlmClient;
import agent.tools.Processes;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The queue: what starts, what waits, and what happens when the program ends. */
@Timeout(value = 150, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class TaskManagerTest {

    @TempDir Path temp;

    private static Block.ToolUse write(String path, String content) {
        return call("w-" + path, "Write", Map.of("path", path, "content", content));
    }

    private static Block.ToolUse read(String path) {
        return call("r-" + path, "Read", Map.of("path", path));
    }

    /** Looks at the queue again and again, like the real program, until this is true. */
    private static void tickUntil(TaskManager manager, java.util.concurrent.Callable<Boolean> done) throws Exception {
        while (!done.call()) {
            manager.tick();
            Thread.sleep(50);
        }
    }

    /** Both agents have to be here at the same moment, otherwise the test fails. */
    private static void meet(CyclicBarrier barrier) {
        try {
            barrier.await(60, TimeUnit.SECONDS);
        } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
            throw new IllegalStateException("The other agent is not working at the same time", e);
        }
    }

    @Test
    void twoAgentsFixTwoBugsAtOnceWhileIKeepEditing() throws Exception {
        var it = new Background(temp);
        it.write("mul.sh", "echo $(( $1 + $2 ))\n");
        it.git("add", "--all");
        it.git("commit", "--quiet", "-m", "second bug");
        it.settings(Map.of("maxCostUsd", 0.10, "test", "true"), Map.of("maxDailyCostUsd", 0.25, "parallel", 3));
        var bothAreWorking = new CyclicBarrier(2, () -> {
            try {
                it.write("add.sh", "# I am editing this file\n"); // now, while both are in the middle of it
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        for (String[] bug : new String[][] {{"add", "+"}, {"mul", "*"}}) {
            String file = bug[0] + ".sh";
            var model = new FakeLlmClient();
            model.behaves(request -> switch (model.requests().size()) {
                case 1 -> read(file);
                case 2 -> {
                    meet(bothAreWorking);
                    yield write(file, "echo $(( $1 " + bug[1] + " $2 ))\n");
                }
                default -> new Block.Text("done");
            });
            it.scripts.put("Fix " + file, model);
        }
        it.scripts.put("Third", new FakeLlmClient().says("done"));
        BackgroundTask add = it.store.add(it.project, "Fix add.sh");
        BackgroundTask mul = it.store.add(it.project, "Fix mul.sh");
        BackgroundTask third = it.store.add(it.project, "Third");

        try (var manager = it.manager()) {
            manager.tick();
            assertEquals(State.RUNNING, it.store.load(add.id()).state());
            assertEquals(State.RUNNING, it.store.load(mul.id()).state());
            // There is a free place, but the two running ones may still use 0.20 of the 0.25 for today.
            String note = it.store.load(third.id()).note();
            assertTrue(note.contains("daily limit"), note);
            tickUntil(manager, () -> it.store.load(third.id()).isOver());
        }
        for (BackgroundTask task : it.store.list()) assertEquals(State.NEEDS_REVIEW, task.state(), task.note());
        assertEquals("echo $(( $1 + $2 ))", it.git("show", "agent/" + add.id() + ":add.sh"));
        assertEquals("echo $(( $1 * $2 ))", it.git("show", "agent/" + mul.id() + ":mul.sh"));
        assertEquals("mul.sh", it.git("diff", "--name-only", "main", "agent/" + mul.id()));
        assertTrue(it.report(add).contains("add.sh") && it.report(mul).contains("mul.sh"));
        assertEquals("# I am editing this file\n", Files.readString(it.project.resolve("add.sh")));
        assertEquals("main", it.git("branch", "--show-current"));
    }

    @Test
    void waitsForTheNextDayWhenTheMoneyIsSpent() throws Exception {
        var it = new Background(temp, false);
        it.ledger.add("earlier", 4.5);
        BackgroundTask task = it.store.add(it.project, "Go");
        try (var manager = it.manager()) {
            manager.tick();
            assertEquals(State.QUEUED, it.store.load(task.id()).state());
            assertTrue(it.store.load(task.id()).note().contains("daily limit"));
        }
        assertTrue(it.llm.requests().isEmpty());
    }

    @Test
    void waitsWithoutDockerAndNothingRunsOnThisComputer() throws Exception {
        var it = new Background(temp, false);
        it.docker = null;
        it.settings(Map.of("setup", "echo x > proof.txt"));
        BackgroundTask task = it.store.add(it.project, "Go");
        try (var manager = it.manager()) {
            manager.tick();
            assertEquals(State.QUEUED, it.store.load(task.id()).state());
            assertTrue(it.store.load(task.id()).note().contains("Docker is not installed"));
            it.store.requestCancel(task.id());
            manager.tick();
            assertEquals(State.CANCELLED, it.store.load(task.id()).state());
        }
        assertFalse(Files.exists(it.worktree(task)));
    }

    @Test
    void onlyOneManagerWorksAndTheOtherTakesOver() throws Exception {
        var it = new Background(temp, false);
        var first = it.manager();
        try (var second = it.manager()) {
            first.tick();
            second.tick();
            assertTrue(first.isActive());
            assertFalse(second.isActive());
            first.close();
            second.tick();
            assertTrue(second.isActive());
        }
    }

    @Test
    void aCloseKeepsTheTaskAndTheNextStartGoesOn() throws Exception {
        var it = new Background(temp);
        var streaming = new CountDownLatch(1);
        it.llm.calls(write("new.txt", "half")).hangsAfter("Now", streaming);
        BackgroundTask task = it.store.add(it.project, "Go");
        try (var manager = it.manager()) {
            manager.tick();
            assertTrue(streaming.await(60, TimeUnit.SECONDS));
        }
        assertEquals(State.RUNNING, it.store.load(task.id()).state());

        it.llm.says("done");
        try (var manager = it.manager()) {
            tickUntil(manager, () -> it.store.load(task.id()).isOver());
        }
        BackgroundTask result = it.store.load(task.id());
        assertEquals(State.NEEDS_REVIEW, result.state(), result.note());
        assertEquals(2, result.starts());
        String history = it.llm.requests().getLast().messages().toString();
        assertTrue(history.contains("half") && history.contains("the program was restarted"), history);
        assertEquals("half", it.git("show", "agent/" + task.id() + ":new.txt"));
    }

    @Test
    void givesUpOnATaskThatKeepsEndingTheProgram() throws Exception {
        var it = new Background(temp, false);
        BackgroundTask task = it.store.add(it.project, "Go");
        for (int i = 0; i < 5; i++) task = task.running();
        it.store.save(task);
        try (var manager = it.manager()) {
            manager.tick();
        }
        BackgroundTask result = it.store.load(task.id());
        assertEquals(State.FAILED, result.state());
        assertTrue(result.note().contains("ended 5 times"), result.note());
    }

    @Test
    void aMistakeInTheSettingsStopsEverythingWithAMessage() throws Exception {
        var it = new Background(temp, false);
        it.settings(Map.of("maxCostUSD", 100));
        BackgroundTask task = it.store.add(it.project, "Go");
        try (var manager = it.manager()) {
            manager.tick();
            assertTrue(manager.problem().contains("maxCostUSD"), manager.problem());
        }
        assertEquals(State.QUEUED, it.store.load(task.id()).state());
    }

    @Test
    void discardAsksFirstAndThenDeletesOnlyThisTask() throws Exception {
        var it = new Background(temp, false);
        Git git = Git.open(it.project, it.home.resolve("no-hooks"));
        BackgroundTask task = it.store.add(it.project, "Go");
        assertThrows(java.io.IOException.class, () -> Discard.run(it.home, task.id(), true), "not over yet");
        var worktree = git.addWorktree(it.worktree(task), task.branch());
        Files.writeString(worktree.folder().resolve("new.txt"), "x");
        git.commitAll(worktree, "work");
        Files.writeString(worktree.folder().resolve("mine.txt"), "x");
        Path precious = Files.createDirectories(temp.resolve("precious"));
        Files.writeString(precious.resolve("file.txt"), "mine");
        link(worktree.folder().resolve("link"), precious);
        it.store.save(task.in(worktree, worktree.folder()).over(State.NEEDS_REVIEW, 0, "done"));

        var question = assertThrows(Discard.NeedsConfirmation.class, () -> Discard.run(it.home, task.id(), false));
        assertTrue(question.getMessage().contains("NOT MERGED"), question.getMessage());
        assertTrue(question.getMessage().contains("not committed"), question.getMessage());
        assertTrue(Files.exists(worktree.folder().resolve("new.txt")));

        Discard.run(it.home, task.id(), true);
        assertFalse(Files.exists(worktree.folder()));
        assertEquals("* main", it.git("branch", "--list"));
        assertEquals("mine", Files.readString(precious.resolve("file.txt")), "never through a link");
        assertEquals(State.CANCELLED, it.store.load(task.id()).state());
    }

    /** On Windows, a link needs special rights, but a junction does not. */
    private static void link(Path link, Path target) throws Exception {
        if (!System.getProperty("os.name").startsWith("Windows")) {
            Files.createSymbolicLink(link, target);
            return;
        }
        var made = Processes.run(List.of("cmd", "/c", "mklink", "/J", link.toString(), target.toString()), "",
                target, java.time.Duration.ofSeconds(20), 10_000);
        assertEquals(0, made.exitCode(), made.err());
    }
}
