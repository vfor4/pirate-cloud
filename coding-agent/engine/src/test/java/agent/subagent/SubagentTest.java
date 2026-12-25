package agent.subagent;

import static agent.testing.FakeLlmClient.call;
import static org.junit.jupiter.api.Assertions.*;

import agent.loop.CancelToken;
import agent.loop.TurnEnd;
import agent.permission.Approver;
import agent.testing.FakeLlmClient;
import agent.testing.TestAgent;
import agent.tools.ToolSpec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class SubagentTest {

    private static final Map<String, String> TASK = Map.of("title", "Find x", "task", "Where is x checked?");

    @TempDir Path temp;

    @Test
    void onlyTheFinalAnswerComesBack() throws Exception {
        var agent = new TestAgent(temp, Approver.NOBODY);
        agent.write("A.java", "class A { /* a detail nobody needs later */ }");
        agent.helper.calls(call("h1", "Read", Map.of("path", "A.java"))).says("In A.java:1");

        var result = agent.turn(call("c1", "Agent", TASK)).getFirst();

        assertEquals("In A.java:1", result.text());
        assertTrue(agent.helper.requests().get(1).messages().toString().contains("a detail nobody needs"));
        assertFalse(agent.request(1).contains("a detail nobody needs"), "its reading stays in its own conversation");
        assertFalse(agent.helper.requests().getFirst().messages().toString().contains("Go"),
                "it does not see the main conversation");
        assertEquals(4 * FakeLlmClient.COST_PER_CALL, agent.session.costUsd(), 1e-9, "its calls count as well");
        assertTrue(Files.readString(agent.home.resolve("traces").resolve(agent.session.id() + ".jsonl"))
                .contains("\"agent\":\"helper\",\"type\":\"tool_call\""));
    }

    @Test
    void itCanOnlyReadAndCannotStartAnotherOne() throws Exception {
        var agent = new TestAgent(temp, TestAgent.ALLOW_ALL);
        agent.helper.calls(call("h1", "Agent", TASK)).calls(call("h2", "Bash", Map.of("command", "echo hi"))).says("ok");
        agent.turn(call("c1", "Agent", TASK));
        assertEquals(List.of("Read", "Glob", "Grep"),
                agent.helper.requests().getFirst().tools().stream().map(ToolSpec::name).toList());
        assertTrue(agent.helper.lastMessageOfRequest(1).toString().contains("There is no tool named 'Agent'"));
        assertTrue(agent.helper.lastMessageOfRequest(2).toString().contains("There is no tool named 'Bash'"));
    }

    @Test
    void whatItReadDoesNotCountAsReadByTheMainAgent() throws Exception {
        var agent = new TestAgent(temp, TestAgent.ALLOW_ALL);
        agent.write("a.txt", "old");
        agent.helper.calls(call("h1", "Read", Map.of("path", "a.txt"))).says("It says old");
        var results = agent.turn(call("c1", "Agent", TASK),
                call("c2", "Edit", Map.of("path", "a.txt", "oldText", "old", "newText", "new")));
        assertTrue(results.get(1).text().contains("Read"), "the main agent has never seen the file: " + results.get(1).text());
        assertEquals("old", agent.read("a.txt"));
    }

    @Test
    void itsCostCountsTowardsTheLimitOfTheTurn() throws Exception {
        var agent = new TestAgent(temp, TestAgent.ALLOW_ALL, "{\"limits\": {\"maxCostUsd\": 0.03}}", null);
        IntStream.range(0, 3).forEach(i -> agent.helper.calls(call("h" + i, "Glob", Map.of("pattern", "*" + i))));
        agent.helper.says("done");
        agent.llm.calls(call("c1", "Agent", TASK));
        assertEquals(TurnEnd.MAX_COST, agent.session.runTurn("Go", new CancelToken()).end());
    }

    @Test
    void ifItRunsIntoItsLimitTheMainAgentIsTold() throws Exception {
        var agent = new TestAgent(temp, TestAgent.ALLOW_ALL, "{\"subagentLimits\": {\"maxSteps\": 1}}", null);
        agent.helper.calls(call("h1", "Glob", Map.of("pattern", "*")));
        var result = agent.turn(call("c1", "Agent", TASK)).getFirst();
        assertTrue(result.isError() && result.text().contains("did not finish"), result.text());
    }

    @Test
    @Timeout(20)
    void stoppingTheTurnStopsIt() throws Exception {
        var agent = new TestAgent(temp, TestAgent.ALLOW_ALL);
        var streaming = new CountDownLatch(1);
        agent.helper.hangsAfter("thinking...", streaming);
        agent.llm.calls(call("c1", "Agent", TASK));
        var cancel = new CancelToken();
        Thread.ofVirtual().start(() -> {
            try {
                streaming.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            cancel.cancel();
        });
        assertEquals(TurnEnd.CANCELLED, agent.session.runTurn("Go", cancel).end());
    }
}
