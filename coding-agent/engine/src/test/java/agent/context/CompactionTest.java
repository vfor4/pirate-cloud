package agent.context;

import static agent.testing.FakeLlmClient.call;
import static org.junit.jupiter.api.Assertions.*;

import agent.llm.LlmRequest;
import agent.llm.StopReason;
import agent.loop.CancelToken;
import agent.loop.TurnEnd;
import agent.message.Block;
import agent.message.Msg;
import agent.testing.TestAgent;
import agent.trace.FileTracer;
import agent.ui.AgentEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Long tasks with a very small context. */
class CompactionTest {

    private static final int FILES = 12;

    @TempDir Path temp;

    private TestAgent agent(int budget) throws Exception {
        return new TestAgent(temp, TestAgent.ALLOW_ALL,
                "{\"context\": {\"budgetTokens\": " + budget + "}, \"limits\": {\"maxSteps\": 200, \"maxCostUsd\": 100}}", null);
    }

    /**
     * Changes "old" to "new" in every file. This model has no memory at all: it works out the next step from the
     * request alone. So it can only finish if every summary keeps what matters.
     */
    private static Block forgetfulWorker(LlmRequest request) {
        List<Block> blocks = new ArrayList<>();
        for (Msg message : request.messages()) {
            if (message instanceof Msg.User user) blocks.addAll(user.blocks());
            if (message instanceof Msg.Assistant answer) blocks.addAll(answer.blocks());
        }
        if (blocks.getLast() instanceof Block.Text text && text.text().contains("Write a summary now")) {
            return new Block.Text("Goal: change old to new. Next steps: see the task list.");
        }
        int open = -1; // the first file that is not done, according to the newest task list
        String lastCall = "";
        for (Block block : blocks) {
            if (block instanceof Block.Text(String text) && text.startsWith("[Your task list]")) {
                open = (int) text.lines().filter(line -> line.startsWith("[x]")).count();
                lastCall = "";
            } else if (block instanceof Block.ToolUse use && use.name().equals("TodoWrite")) {
                open = (int) use.input().get("items").findValues("status").stream()
                        .filter(status -> status.asText().equals("done")).count();
                lastCall = "";
            } else if (block instanceof Block.ToolUse use) {
                lastCall = use.name();
            }
        }
        if (open == FILES) return new Block.Text("All files are changed.");
        String id = "c" + request.messages().size() + "-" + open;
        if (open < 0 || lastCall.equals("Edit")) {
            List<Map<String, String>> items = new ArrayList<>();
            for (int i = 0; i < FILES; i++) {
                items.add(Map.of("text", "f" + i + ".txt", "status", i <= open ? "done" : "pending"));
            }
            return call(id, "TodoWrite", Map.of("items", items));
        }
        String path = "f" + open + ".txt";
        return lastCall.equals("Read")
                ? call(id, "Edit", Map.of("path", path, "oldText", "old " + open, "newText", "new " + open))
                : call(id, "Read", Map.of("path", path));
    }

    @Test
    void aLongTaskIsFinishedAcrossSeveralSummaries() throws Exception {
        TestAgent agent = agent(4500);
        agent.write("AGENT.md", "Always use tabs.");
        for (int i = 0; i < FILES; i++) agent.write("f" + i + ".txt", "old " + i + "\n" + "some text\n".repeat(150));
        agent.llm.behaves(CompactionTest::forgetfulWorker);

        var result = agent.session.runTurn("Change old to new in f0.txt to f11.txt", new CancelToken());

        assertEquals("All files are changed.", result.text());
        for (int i = 0; i < FILES; i++) assertTrue(agent.read("f" + i + ".txt").startsWith("new " + i + "\n"));
        var reductions = agent.events.stream().filter(AgentEvent.ContextReduced.class::isInstance)
                .map(AgentEvent.ContextReduced.class::cast).toList();
        assertTrue(reductions.size() >= 2, "only " + reductions.size() + " summaries");
        assertTrue(reductions.stream().allMatch(it -> it.tokensAfter() < it.tokensBefore()), reductions.toString());

        // Every new start has the instructions, the task list and the request, word for word.
        String last = agent.request(agent.llm.requests().size() - 1);
        for (String part : List.of("Always use tabs.", "Next steps: see the task list", "[x] f0.txt",
                "Change old to new in f0.txt to f11.txt")) {
            assertTrue(last.contains(part), part + " is missing in " + last);
        }
        // What the Inspector shows: the summaries, and that most input came from the cache.
        Path trace = agent.home.resolve("traces").resolve(agent.session.id() + ".jsonl");
        assertEquals(reductions.size(), Files.readString(trace).lines()
                .filter(line -> line.contains("\"type\":\"compaction\"")).count());
        assertEquals("compaction", firstCompaction(trace));
        assertTrue(agent.session.costReport().matches("(?s).*[6-9]\\d% of them from the cache.*"),
                agent.session.costReport());
    }

    private static String firstCompaction(Path trace) throws Exception {
        for (int i = 0; ; i++) {
            var record = FileTracer.read(trace, i);
            if (record.get("type").asText().equals("compaction")) return record.get("type").asText();
        }
    }

    @Test
    void withoutAUsableSummaryTheConversationGoesOnUnchanged() throws Exception {
        TestAgent agent = agent(100_000);
        agent.llm.says("Hello");
        agent.session.runTurn("Hi", new CancelToken());
        agent.llm.answers(StopReason.MAX_TOKENS, new Block.Text("Goal: half a sum"));
        assertTrue(agent.session.compact(new CancelToken()).contains("unchanged"));
        agent.llm.fails("overloaded");
        assertTrue(agent.session.compact(new CancelToken()).contains("unchanged"));
        agent.llm.says("Still here");
        assertEquals("Still here", agent.session.runTurn("And now?", new CancelToken()).text());
        assertTrue(agent.request(3).contains("Hello"));
    }

    @Test
    void afterASummaryAFileMustBeReadAgainBeforeAChange() throws Exception {
        TestAgent agent = agent(100_000);
        agent.write("a.txt", "one");
        agent.turn(call("c1", "Read", Map.of("path", "a.txt")));
        agent.llm.says("Goal: nothing");
        assertTrue(agent.session.compact(new CancelToken()).startsWith("Summarized"));
        var results = agent.turn(call("c2", "Edit", Map.of("path", "a.txt", "oldText", "one", "newText", "two")));
        assertTrue(results.getFirst().text().contains("Read a.txt first"), results.toString());
    }

    @Test
    void aFullContextWindowIsHandledOnce() throws Exception {
        TestAgent agent = agent(100_000);
        agent.llm.says("Hello");
        agent.session.runTurn("Hi", new CancelToken());
        agent.llm.answers(StopReason.MODEL_CONTEXT_WINDOW_EXCEEDED, new Block.Text("cut")).says("Goal: x").says("Done");
        assertEquals("Done", agent.session.runTurn("Go on", new CancelToken()).text());
        agent.llm.answers(StopReason.MODEL_CONTEXT_WINDOW_EXCEEDED, new Block.Text("cut")).says("Goal: x")
                .answers(StopReason.MODEL_CONTEXT_WINDOW_EXCEEDED, new Block.Text("cut"));
        assertEquals(TurnEnd.CONTEXT_FULL, agent.session.runTurn("Go on", new CancelToken()).end());
    }
}
