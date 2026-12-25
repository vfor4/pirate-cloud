package agent.hooks;

import static agent.testing.FakeLlmClient.call;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import agent.loop.CancelToken;
import agent.loop.TurnResult;
import agent.permission.Approver;
import agent.testing.TestAgent;
import agent.tools.Shell;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runs the example hooks from samples/extensions with the complete agent. */
class HooksTest {

    private static final Path SAMPLES = Path.of("../samples/extensions").toAbsolutePath().normalize();

    @TempDir Path temp;

    @BeforeEach
    void setUp() {
        assumeTrue(Shell.findBash().isPresent(), "no bash here");
    }

    private TestAgent agent(String hooks, Approver approver) throws IOException {
        Path home = Files.createDirectories(temp.resolve("home"));
        String samples = SAMPLES.toString().replace('\\', '/');
        Files.writeString(home.resolve("settings.json"),
                "{\"hooks\": " + hooks.replace("SAMPLES", samples) + "}");
        return new TestAgent(temp, approver);
    }

    @Test
    void aHookBlocksACommandBeforeTheUserIsAsked() throws Exception {
        var questions = new AtomicInteger();
        var agent = agent("{\"beforeTool\": [{\"tool\": \"Bash\", \"command\": \"bash 'SAMPLES/hooks/no-push.sh'\"}]}", request -> {
            questions.incrementAndGet();
            return new Approver.AllowOnce();
        });

        var results = agent.turn(call("c1", "Bash", Map.of("command", "git push origin main")),
                call("c2", "Bash", Map.of("command", "echo hello")));

        assertTrue(results.get(0).isError());
        assertTrue(results.get(0).text().contains("Pushing is my job"), results.get(0).text());
        assertEquals("hello", results.get(1).text());
        assertEquals(1, questions.get(), "only the harmless command came to the user");
    }

    @Test
    void aHookCanNotAllowWhatTheUserDenies() throws Exception {
        var agent = agent("{\"beforeTool\": [{\"command\": \"echo allow; exit 0\"}]}",
                request -> new Approver.Deny("no"));
        assertTrue(agent.turn(call("c1", "Bash", Map.of("command", "echo hello"))).getFirst().isError());
    }

    @Test
    void aBrokenGuardKeepsTheDoorClosed() throws Exception {
        var agent = agent("{\"beforeTool\": [{\"command\": \"bash no-such-file.sh\"}]}", TestAgent.ALLOW_ALL);
        var result = agent.turn(call("c1", "Bash", Map.of("command", "echo hello"))).getFirst();
        assertTrue(result.isError() && result.text().contains("the hook itself failed"), result.text());
    }

    @Test
    void aHookAfterAnEditTellsTheModelWhatIsWrong() throws Exception {
        var agent = agent("{\"afterTool\": [{\"tool\": \"Edit|Write\", \"command\": \"bash 'SAMPLES/hooks/no-tabs.sh'\"}]}",
                TestAgent.ALLOW_ALL);
        var results = agent.turn(call("c1", "Write", Map.of("path", "a.txt", "content", "\tx")),
                call("c2", "Write", Map.of("path", "b.txt", "content", "  x")));
        assertTrue(results.get(0).text().contains("spaces, not tabs"), results.get(0).text());
        assertFalse(results.get(0).isError(), "the file was written, so the call did not fail");
        assertFalse(results.get(1).text().contains("spaces, not tabs"), results.get(1).text());
    }

    @Test
    void aStopHookSendsTheAgentBackUntilTheTestsPass() throws Exception {
        var agent = agent("{\"stop\": [{\"command\": \"bash 'SAMPLES/hooks/tests-must-pass.sh'\"}]}", TestAgent.ALLOW_ALL);
        agent.write("test.sh", "[ -f done.txt ] || { echo done.txt is missing; exit 1; }");
        agent.llm.says("All done!").calls(call("c1", "Write", Map.of("path", "done.txt", "content", "x"))).says("Now really");

        TurnResult result = agent.session.runTurn("Go", new CancelToken());

        assertEquals("Now really", result.text());
        assertTrue(agent.llm.lastMessageOfRequest(1).toString().contains("done.txt is missing"));
    }

    @Test
    void aStopHookCannotKeepTheAgentRunningForever() throws Exception {
        var agent = agent("{\"stop\": [{\"command\": \"echo never good enough; exit 2\"}]}", TestAgent.ALLOW_ALL);
        agent.llm.says("1").says("2").says("3").says("4");
        assertEquals("4", agent.session.runTurn("Go", new CancelToken()).text());
    }

    @Test
    void theExampleSettingsAreValid() throws Exception {
        var settings = agent.config.UserSettings.load(SAMPLES);
        assertFalse(settings.hooks().isEmpty());
        assertTrue(settings.mcpServers().containsKey("notes"));
    }

    @Test
    void settingsWithAMistakeAreNotIgnored() {
        var error = assertThrows(IOException.class, () -> agent("{\"beforeTol\": []}", TestAgent.ALLOW_ALL));
        assertTrue(error.getMessage().contains("beforeTol"), error.getMessage());
    }
}
