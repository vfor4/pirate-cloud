package agent.loop;

import static agent.testing.FakeLlmClient.call;
import static org.junit.jupiter.api.Assertions.*;

import agent.hooks.Hooks;
import agent.message.Block;
import agent.permission.Approver;
import agent.permission.Decision;
import agent.permission.PermissionGate;
import agent.testing.FakeTool;
import agent.testing.Permissions;
import agent.tools.Access;
import agent.tools.Tool;
import agent.tools.ToolRegistry;
import agent.tools.ToolStatus;
import agent.trace.Redactor;
import agent.trace.TraceEntry;
import agent.ui.AgentEvent;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ToolExecutorTest {

    private final List<AgentEvent> events = new CopyOnWriteArrayList<>();
    private final List<TraceEntry> trace = new CopyOnWriteArrayList<>();
    private final CancelToken cancel = new CancelToken();

    private ToolExecutor executor(Tool... tools) {
        return executor(Permissions.allowAll(), tools);
    }

    private ToolExecutor executor(PermissionGate permissions, Tool... tools) {
        return new ToolExecutor(new ToolRegistry(List.of(tools)), permissions, Hooks.NONE, events::add,
                new Redactor(List.of("my-secret-key")), trace::add, 1_000, true);
    }

    private static Block.ToolUse use(String id, String tool, String value) {
        return call(id, tool, Map.of("value", value));
    }

    @Test
    void returnsResultsInCallOrderEvenIfTheyFinishInAnotherOrder() {
        var bIsDone = new CountDownLatch(1);
        var read = new FakeTool("Read", Access.READ, value -> {
            if (value.equals("a")) bIsDone.await();
            if (value.equals("b")) bIsDone.countDown();
            return "content of " + value;
        });
        var results = executor(read).runAll(List.of(use("c1", "Read", "a"), use("c2", "Read", "b")), cancel);
        assertEquals(List.of(
                new Block.ToolResult("c1", "content of a", false),
                new Block.ToolResult("c2", "content of b", false)), results);
    }

    @Test
    void runsReadsTogether() {
        var bothAreHere = new CyclicBarrier(2); // opens only if two calls run at the same time
        var read = new FakeTool("Read", Access.READ, value -> {
            bothAreHere.await(3, TimeUnit.SECONDS);
            return "ok";
        });
        var results = executor(read).runAll(List.of(use("c1", "Read", "a"), use("c2", "Read", "b")), cancel);
        assertTrue(results.stream().noneMatch(Block.ToolResult::isError), results.toString());
    }

    @Test
    void runsChangesOneAtATimeAndInOrder() {
        var active = new AtomicInteger();
        var order = new CopyOnWriteArrayList<String>();
        var edit = new FakeTool("Edit", Access.EDIT, value -> {
            if (active.incrementAndGet() > 1) throw new IllegalStateException("two edits at once");
            Thread.sleep(20);
            order.add(value);
            active.decrementAndGet();
            return "ok";
        });
        var calls = List.of(use("c1", "Edit", "1"), use("c2", "Edit", "2"), use("c3", "Edit", "3"));
        var results = executor(edit).runAll(calls, cancel);
        assertTrue(results.stream().noneMatch(Block.ToolResult::isError), results.toString());
        assertEquals(List.of("1", "2", "3"), order);
    }

    @Test
    void aReadAfterAnEditSeesTheEdit() {
        var file = new StringBuffer("old");
        var read = new FakeTool("Read", Access.READ, value -> file.toString());
        var edit = new FakeTool("Edit", Access.EDIT, value -> {
            Thread.sleep(20);
            file.replace(0, file.length(), value);
            return "ok";
        });
        var calls = List.of(use("c1", "Read", "f"), use("c2", "Edit", "new"), use("c3", "Read", "f"));
        var results = executor(read, edit).runAll(calls, cancel);
        assertEquals("old", results.get(0).text());
        assertEquals("new", results.get(2).text());
    }

    @Test
    void aCrashBecomesAnErrorResultAndOtherCallsStillRun() {
        var read = new FakeTool("Read", Access.READ, value -> {
            if (value.equals("bad")) throw new IllegalStateException("disk on fire");
            return "ok";
        });
        var results = executor(read).runAll(List.of(use("c1", "Read", "bad"), use("c2", "Read", "a")), cancel);
        assertTrue(results.get(0).isError());
        assertTrue(results.get(0).text().contains("disk on fire"));
        assertEquals(new Block.ToolResult("c2", "ok", false), results.get(1));
    }

    @Test
    void anUnknownToolNamesTheRealOnes() {
        var read = new FakeTool("Read", Access.READ, value -> "ok");
        var result = executor(read).runAll(List.of(use("c1", "ReadFile", "a")), cancel).getFirst();
        assertTrue(result.isError());
        assertTrue(result.text().contains("ReadFile") && result.text().contains("Read"), result.text());
    }

    @Test
    void invalidInputIsExplainedAndTheToolDoesNotRun() {
        var read = new FakeTool("Read", Access.READ, value -> "ok");
        var result = executor(read).runAll(List.of(call("c1", "Read", Map.of())), cancel).getFirst();
        assertTrue(result.isError());
        assertTrue(result.text().contains("Missing required parameter 'value'"), result.text());
        assertEquals(0, read.runs());
    }

    @Test
    void longOutputIsCutAndSaysSo() {
        var read = new FakeTool("Read", Access.READ, value -> "x".repeat(5_000));
        var result = executor(read).runAll(List.of(use("c1", "Read", "a")), cancel).getFirst();
        assertFalse(result.isError());
        assertTrue(result.text().length() < 1_300, "length was " + result.text().length());
        assertTrue(result.text().contains("cut"), result.text());
    }

    @Test
    void secretsAreRemovedBeforeAnyoneSeesTheOutput() {
        var read = new FakeTool("Read", Access.READ, value -> "key=my-secret-key!");
        var result = executor(read).runAll(List.of(use("c1", "Read", "a")), cancel).getFirst();
        assertEquals("key=[REDACTED]!", result.text());
        assertFalse(events.toString().contains("my-secret-key"));
        assertFalse(trace.toString().contains("my-secret-key"));
        assertEquals(1, trace.size());
    }

    @Test
    void aDeniedCallDoesNotRunAndTheReasonReachesTheModelAndTheTrace() {
        var bash = new FakeTool("Bash", Access.EXECUTE, value -> "ran");
        var gate = Permissions.gate((query, mode, rules) -> new Decision.Ask("default mode", false),
                request -> new Approver.Deny("use the other script"));
        var result = executor(gate, bash).runAll(List.of(use("c1", "Bash", "x")), cancel).getFirst();
        assertTrue(result.isError());
        assertTrue(result.text().contains("use the other script"), result.text());
        assertEquals(0, bash.runs());
        var entry = (TraceEntry.ToolCall) trace.getFirst();
        assertEquals("denied by the user", entry.permission());
        assertEquals("default mode", entry.why());
        assertEquals(ToolStatus.DENIED, entry.status());
        assertTrue(events.stream().noneMatch(AgentEvent.ToolStarted.class::isInstance));
    }

    @Test
    void ifThePermissionCheckCrashesNothingRuns() {
        var bash = new FakeTool("Bash", Access.EXECUTE, value -> "ran");
        var gate = Permissions.gate((query, mode, rules) -> {
            throw new IllegalStateException("bug");
        }, Approver.NOBODY);
        assertTrue(executor(gate, bash).runAll(List.of(use("c1", "Bash", "x")), cancel).getFirst().isError());
        assertEquals(0, bash.runs());
    }

    @Test
    void cancelWhileTheUserIsAsked() {
        var bash = new FakeTool("Bash", Access.EXECUTE, value -> "ran");
        var gate = Permissions.gate((query, mode, rules) -> new Decision.Ask("default mode", false), request -> {
            cancel.cancel();
            Thread.sleep(60_000);
            return new Approver.AllowOnce();
        });
        var results = executor(gate, bash).runAll(List.of(use("c1", "Bash", "x"), use("c2", "Bash", "y")), cancel);
        assertEquals(List.of("Cancelled by the user.", "Cancelled by the user."),
                results.stream().map(Block.ToolResult::text).toList());
        assertEquals(0, bash.runs());
    }

    @Test
    void emptyOutputIsReplaced() {
        var read = new FakeTool("Read", Access.READ, value -> "");
        var result = executor(read).runAll(List.of(use("c1", "Read", "a")), cancel).getFirst();
        assertEquals("(no output)", result.text());
    }

    @Test
    void aToolThatIgnoresTheCancelCannotBlockIt() throws Exception {
        var running = new CountDownLatch(1);
        var testIsOver = new AtomicBoolean();
        var stubborn = new FakeTool("Bash", Access.EXECUTE, value -> {
            running.countDown();
            while (!testIsOver.get()) LockSupport.parkNanos(1_000_000); // returns at once when interrupted
            return "late";
        });
        Thread.ofVirtual().start(() -> {
            try {
                running.await();
            } catch (InterruptedException ignored) {
                return;
            }
            cancel.cancel();
        });
        try {
            var results = executor(stubborn).runAll(List.of(use("c1", "Bash", "x")), cancel);
            assertEquals(List.of(new Block.ToolResult("c1", "Cancelled by the user.", true)), results);
        } finally {
            testIsOver.set(true);
        }
    }

    @Test
    void cancelKeepsFinishedResultsAndAnswersTheRest() throws Exception {
        var slowIsRunning = new CountDownLatch(1);
        var read = new FakeTool("Read", Access.READ, value -> "done");
        var bash = new FakeTool("Bash", Access.EXECUTE, value -> {
            slowIsRunning.countDown();
            Thread.sleep(60_000);
            return "never";
        });
        Thread.ofVirtual().start(() -> {
            try {
                slowIsRunning.await();
            } catch (InterruptedException ignored) {
                return;
            }
            cancel.cancel();
        });
        var calls = List.of(use("c1", "Read", "a"), use("c2", "Bash", "sleep"), use("c3", "Bash", "later"));
        var results = executor(read, bash).runAll(calls, cancel);
        assertEquals(List.of(
                new Block.ToolResult("c1", "done", false),
                new Block.ToolResult("c2", "Cancelled by the user.", true),
                new Block.ToolResult("c3", "Cancelled by the user.", true)), results);
        assertEquals(1, bash.runs(), "a call that comes after the cancel must not start");
    }

    @Test
    void reportsEveryCallButStartsOnlyTheOnesThatRan() {
        var read = new FakeTool("Read", Access.READ, value -> "ok");
        executor(read).runAll(List.of(use("c1", "Read", "a"), use("c2", "Nope", "b")), cancel);
        assertEquals(List.of("c1"), events.stream()
                .filter(AgentEvent.ToolStarted.class::isInstance)
                .map(event -> ((AgentEvent.ToolStarted) event).callId()).toList());
        assertEquals(List.of("c1", "c2"), events.stream()
                .filter(AgentEvent.ToolFinished.class::isInstance)
                .map(event -> ((AgentEvent.ToolFinished) event).callId()).sorted().toList());
    }

    @Test
    void skippingAnswersEveryCallWithoutRunningIt() {
        var read = new FakeTool("Read", Access.READ, value -> "ok");
        var results = executor(read).skipAll(List.of(use("c1", "Read", "a"), use("c2", "Read", "b")), "Not run.");
        assertEquals(List.of(
                new Block.ToolResult("c1", "Not run.", true),
                new Block.ToolResult("c2", "Not run.", true)), results);
        assertEquals(0, read.runs());
    }
}
