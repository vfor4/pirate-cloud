package agent.loop;

import static agent.testing.FakeLlmClient.call;
import static org.junit.jupiter.api.Assertions.*;

import agent.llm.StopReason;
import agent.hooks.Hooks;
import agent.message.Block;
import agent.message.History;
import agent.message.Msg;
import agent.testing.Contexts;
import agent.testing.FakeLlmClient;
import agent.testing.FakeTool;
import agent.testing.Permissions;
import agent.tools.Access;
import agent.tools.ToolRegistry;
import agent.trace.Redactor;
import agent.trace.Tracer;
import agent.ui.AgentEvent;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Many tests end with a second turn. That is how they prove that the history is still valid: {@link FakeLlmClient}
 * rejects a broken one, just like the real API.
 */
@Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class AgentLoopTest {

    private final FakeLlmClient llm = new FakeLlmClient();
    private final History history = new History(History.Listener.NONE);
    private final List<AgentEvent> events = new CopyOnWriteArrayList<>();
    private final FakeTool read = new FakeTool("Read", Access.READ, value -> {
        if (value.equals("missing.txt")) throw new IllegalArgumentException("No such file: missing.txt");
        return "content of " + value;
    });

    private AgentLoop loop(LoopLimits limits, FakeTool... extraTools) {
        var tools = new java.util.ArrayList<agent.tools.Tool>(List.of(extraTools));
        tools.add(read);
        var registry = new ToolRegistry(tools);
        var context = Contexts.plain(registry);
        return new AgentLoop(
                llm,
                context,
                Contexts.never(context),
                new ToolExecutor(registry, Permissions.allowAll(), Hooks.NONE, events::add, new Redactor(List.of()), Tracer.NONE, 10_000, true),
                limits,
                Hooks.NONE,
                events::add);
    }

    private TurnResult run(String text) {
        return loop(LoopLimits.DEFAULT).runTurn(history, Msg.User.text(text), new CancelToken());
    }

    private static Block.ToolUse readCall(String id, String path) {
        return call(id, "Read", Map.of("value", path));
    }

    private void nextTurnWorks() {
        llm.says("still here");
        assertEquals("still here", run("continue").text());
    }

    // ---- the normal way ----

    @Test
    void answersWithoutTools() {
        llm.says("Hello!");
        TurnResult result = run("Hi");
        assertEquals(TurnEnd.COMPLETED, result.end());
        assertEquals("Hello!", result.text());
        assertEquals(1, result.steps());
        assertEquals(FakeLlmClient.COST_PER_CALL, result.costUsd(), 1e-9);
        nextTurnWorks();
    }

    @Test
    void runsAToolAndSendsTheResultBack() {
        llm.calls(readCall("c1", "a.txt")).says("I read it.");
        TurnResult result = run("Read a.txt");
        assertEquals("I read it.", result.text());
        assertEquals(2, result.steps());
        assertEquals(
                new Msg.User(List.of(new Block.ToolResult("c1", "content of a.txt", false))),
                llm.lastMessageOfRequest(1));
    }

    @Test
    void returnsAllResultsOfOneAnswerInOneMessage() {
        llm.calls(readCall("c1", "a"), readCall("c2", "b"), readCall("c3", "c")).says("done");
        run("Read three files");
        assertEquals(new Msg.User(List.of(
                new Block.ToolResult("c1", "content of a", false),
                new Block.ToolResult("c2", "content of b", false),
                new Block.ToolResult("c3", "content of c", false))), llm.lastMessageOfRequest(1));
    }

    @Test
    void aToolFailureGoesToTheModelAndTheTurnContinues() {
        llm.calls(readCall("c1", "missing.txt")).says("That file does not exist.");
        assertEquals(TurnEnd.COMPLETED, run("Read missing.txt").end());
        var message = (Msg.User) llm.lastMessageOfRequest(1);
        var toolResult = (Block.ToolResult) message.blocks().getFirst();
        assertTrue(toolResult.isError());
        assertTrue(toolResult.text().contains("No such file"));
    }

    @Test
    void streamsTextAndFinishesWithOneFinalEvent() {
        llm.answers(StopReason.TOOL_USE, new Block.Text("Let me look."), readCall("c1", "a")).says("Found it.");
        TurnResult result = run("Look");
        assertEquals(List.of("Let me look.", "Found it."), events.stream()
                .filter(AgentEvent.TextDelta.class::isInstance)
                .map(event -> ((AgentEvent.TextDelta) event).text()).toList());
        assertEquals(2, events.stream().filter(AgentEvent.ModelCallFinished.class::isInstance).count());
        assertEquals(1, events.stream().filter(AgentEvent.TurnFinished.class::isInstance).count());
        assertEquals(new AgentEvent.TurnFinished(result), events.getLast());
    }

    // ---- limits ----

    @Test
    void stopsAtTheStepLimit() {
        llm.calls(readCall("c1", "a")).calls(readCall("c2", "b"));
        TurnResult result = loop(new LoopLimits(2, 1.00, 3)).runTurn(history, Msg.User.text("Go"), new CancelToken());
        assertEquals(TurnEnd.MAX_STEPS, result.end());
        assertEquals(2, result.steps());
        nextTurnWorks();
    }

    @Test
    void stopsAtTheCostLimit() {
        llm.calls(readCall("c1", "a"));
        TurnResult result = loop(new LoopLimits(50, 0.005, 3)).runTurn(history, Msg.User.text("Go"), new CancelToken());
        assertEquals(TurnEnd.MAX_COST, result.end());
        nextTurnWorks();
    }

    @Test
    void stopsWhenTheModelRepeatsTheSameCall() {
        llm.calls(readCall("c1", "a")).calls(readCall("c2", "a")).calls(readCall("c3", "a"));
        assertEquals(TurnEnd.REPEATED_CALL, run("Go").end());
        assertEquals(2, read.runs(), "the third identical call must not run");
        nextTurnWorks();
    }

    // ---- other stop reasons ----

    @Test
    void neverRunsACallThatWasCutOff() {
        llm.answers(StopReason.MAX_TOKENS, readCall("c1", "a")).says("Smaller now.");
        assertEquals(TurnEnd.COMPLETED, run("Go").end());
        assertEquals(0, read.runs());
        var message = (Msg.User) llm.lastMessageOfRequest(1);
        assertTrue(((Block.ToolResult) message.blocks().getFirst()).isError());
    }

    @Test
    void asksTheModelToContinueCutOffTextButOnlyTwice() {
        llm.answers(StopReason.MAX_TOKENS, new Block.Text("one"))
                .answers(StopReason.MAX_TOKENS, new Block.Text("two"))
                .answers(StopReason.MAX_TOKENS, new Block.Text("three"));
        TurnResult result = run("Write a book");
        assertEquals(TurnEnd.OUTPUT_LIMIT, result.end());
        assertEquals(3, result.steps());
        nextTurnWorks();
    }

    @Test
    void givingUpOnACutOffCallStillLeavesAValidHistory() {
        llm.answers(StopReason.MAX_TOKENS, readCall("c1", "a"))
                .answers(StopReason.MAX_TOKENS, readCall("c2", "b"))
                .answers(StopReason.MAX_TOKENS, readCall("c3", "c"));
        assertEquals(TurnEnd.OUTPUT_LIMIT, run("Go").end());
        assertEquals(0, read.runs());
        nextTurnWorks();
    }

    @Test
    void resendsAPausedAnswerWithoutAddingAnything() {
        llm.answers(StopReason.PAUSE_TURN, new Block.Text("working")).says("done");
        assertEquals("done", run("Go").text());
        assertInstanceOf(Msg.Assistant.class, llm.lastMessageOfRequest(1));
    }

    @Test
    void aRefusalRunsNothing() {
        llm.answers(StopReason.REFUSAL, readCall("c1", "a"));
        assertEquals(TurnEnd.REFUSED, run("Go").end());
        assertEquals(0, read.runs());
        nextTurnWorks();
    }

    @Test
    void anUnknownStopReasonIsAnErrorNotAGuess() {
        llm.answers(StopReason.UNKNOWN, readCall("c1", "a"));
        assertEquals(TurnEnd.ERROR, run("Go").end());
        assertEquals(0, read.runs());
        nextTurnWorks();
    }

    @Test
    void anEmptyAnswerIsNotStored() {
        llm.answers(StopReason.END_TURN);
        TurnResult result = run("Go");
        assertEquals(TurnEnd.COMPLETED, result.end());
        assertFalse(result.text().isBlank(), "the user should see that nothing came");
        nextTurnWorks();
    }

    @Test
    void anAnswerCutOffWhileThinkingIsNotStored() {
        llm.answers(StopReason.MAX_TOKENS, new Block.Thinking("hmm")).says("done");
        assertEquals("done", run("Go").text());
        assertTrue(llm.requests().getLast().messages().stream().noneMatch(Msg.Assistant.class::isInstance));
    }

    @Test
    void aToolStopWithoutCallsIsAnError() {
        llm.answers(StopReason.TOOL_USE, new Block.Text("I will..."));
        assertEquals(TurnEnd.ERROR, run("Go").end());
        nextTurnWorks();
    }

    @Test
    void callsInAFinishedAnswerAreAnsweredButNotRun() {
        llm.answers(StopReason.END_TURN, new Block.Text("Bye"), readCall("c1", "a"));
        assertEquals(TurnEnd.COMPLETED, run("Go").end());
        assertEquals(0, read.runs());
        nextTurnWorks();
    }

    // ---- things that go wrong ----

    @Test
    void tellsTheUiWhenAnAnswerStartsAgain() {
        llm.retriesThenSays("The ans", "connection lost", "The answer.");
        assertEquals("The answer.", run("Go").text());
        assertEquals(List.of(
                new AgentEvent.TextDelta("The ans"),
                new AgentEvent.StreamReset("connection lost"),
                new AgentEvent.TextDelta("The answer.")), events.subList(0, 3));
    }

    @Test
    void aFailedModelCallEndsTheTurnButNotTheConversation() {
        llm.fails("The API is down");
        TurnResult result = run("Go");
        assertEquals(TurnEnd.ERROR, result.end());
        assertTrue(result.text().contains("The API is down"));
        assertEquals(new AgentEvent.TurnFinished(result), events.getLast());
        nextTurnWorks();
    }

    @Test
    void cancelWhileTheModelWrites() throws Exception {
        var streaming = new CountDownLatch(1);
        var cancel = new CancelToken();
        llm.hangsAfter("The answer is", streaming);
        Thread.ofVirtual().start(() -> {
            try {
                streaming.await();
            } catch (InterruptedException ignored) {
                return;
            }
            cancel.cancel();
        });
        TurnResult result = loop(LoopLimits.DEFAULT).runTurn(history, Msg.User.text("Go"), cancel);
        assertEquals(TurnEnd.CANCELLED, result.end());

        nextTurnWorks();
        boolean modelKnows = llm.requests().getLast().messages().stream()
                .anyMatch(message -> message instanceof Msg.User user
                        && user.toString().contains("interrupted")
                        && user.toString().contains("The answer is"));
        assertTrue(modelKnows, "the next request should say that the answer was interrupted and quote it");
    }

    @Test
    void cancelWhileAToolRuns() throws Exception {
        var running = new CountDownLatch(1);
        var cancel = new CancelToken();
        var bash = new FakeTool("Bash", Access.EXECUTE, value -> {
            running.countDown();
            Thread.sleep(60_000);
            return "never";
        });
        Thread.ofVirtual().start(() -> {
            try {
                running.await();
            } catch (InterruptedException ignored) {
                return;
            }
            cancel.cancel();
        });
        llm.calls(readCall("c1", "a"), call("c2", "Bash", Map.of("value", "sleep")));
        TurnResult result = loop(LoopLimits.DEFAULT, bash).runTurn(history, Msg.User.text("Go"), cancel);
        assertEquals(TurnEnd.CANCELLED, result.end());
        assertEquals(1, result.steps(), "the model must not be called again after a cancel");
        llm.says("still here");
        assertEquals("still here", loop(LoopLimits.DEFAULT, bash)
                .runTurn(history, Msg.User.text("continue"), new CancelToken()).text());
    }
}
