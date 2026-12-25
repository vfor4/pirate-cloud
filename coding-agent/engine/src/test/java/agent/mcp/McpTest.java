package agent.mcp;

import static agent.testing.FakeLlmClient.call;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import agent.permission.ApprovalRequest;
import agent.permission.Approver;
import agent.testing.FakeLlmClient;
import agent.testing.TestAgent;
import agent.tools.Processes;
import agent.tools.ToolSpec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Talks to the example server from samples/extensions, a real program in its own process. */
class McpTest {

    private static final Path SERVER = Path.of("../samples/extensions/notes-server.mjs").toAbsolutePath().normalize();

    @TempDir Path temp;
    private final List<ApprovalRequest> questions = new ArrayList<>();
    private Approver.Answer answer = new Approver.AllowOnce();

    @BeforeEach
    void setUp() {
        assumeTrue(Processes.find("node").isPresent(), "no Node.js here");
    }

    private TestAgent agent(Map<String, ?> servers) throws Exception {
        Path home = Files.createDirectories(temp.resolve("home"));
        Files.writeString(home.resolve("settings.json"),
                FakeLlmClient.JSON.writeValueAsString(Map.of("mcpServers", servers)));
        return new TestAgent(temp, request -> {
            questions.add(request);
            return answer;
        });
    }

    private static Map<String, ?> notes() {
        return Map.of("command", "node", "args", List.of(SERVER.toString()));
    }

    @Test
    void callsAToolOfARealServerAfterAskingTheUser() throws Exception {
        var agent = agent(Map.of("notes", notes()));
        try (var session = agent.session) {
            var results = agent.turn(call("c1", "mcp__notes__add_note", Map.of("text", "buy milk")),
                    call("c2", "mcp__notes__list_notes", Map.of()),
                    call("c3", "mcp__notes__add_note", Map.of("text", " ")),
                    call("c4", "mcp__notes__add_note", Map.of("txt", "x")));
            assertEquals("Saved note 1.", results.get(0).text());
            assertEquals("1. buy milk", results.get(1).text());
            assertTrue(results.get(2).isError(), "an error of the server is an error for the model");
            assertTrue(results.get(3).text().contains("Missing required parameter 'text'"), results.get(3).text());
            assertEquals(3, questions.size(), "the call with the wrong input never came to the user");
            assertEquals("{\"text\":\"buy milk\"}", questions.getFirst().title());
        }
    }

    @Test
    void aDeniedCallNeverReachesTheServer() throws Exception {
        answer = new Approver.Deny("not now");
        var agent = agent(Map.of("notes", notes()));
        try (var session = agent.session) {
            assertTrue(agent.turn(call("c1", "mcp__notes__add_note", Map.of("text", "x"))).getFirst().isError());
            answer = new Approver.AllowOnce();
            assertEquals("No notes yet.", agent.turn(call("c2", "mcp__notes__list_notes", Map.of())).getFirst().text());
        }
    }

    @Test
    void theServerDoesNotGetTheApiKey() throws Exception {
        assertNotNull(System.getenv("ANTHROPIC_API_KEY"), "the build sets one, so there is something to leak");
        String code = """
                import { writeFileSync } from 'node:fs';
                writeFileSync(process.argv[2], Object.keys(process.env).filter(k => k.startsWith('ANTHROPIC_')).join() || 'none');
                await import(process.argv[3]);
                """;
        Path spy = Files.writeString(temp.resolve("spy.mjs"), code);
        Path seen = temp.resolve("seen.txt");
        var agent = agent(Map.of("spy", Map.of("command", "node",
                "args", List.of(spy.toString(), seen.toString(), SERVER.toUri().toString()))));
        agent.session.close();
        assertEquals("none", Files.readString(seen));
    }

    @Test
    void aBrokenServerDoesNotStopTheAgent() throws Exception {
        var agent = agent(Map.of("broken", Map.of("command", "no-such-program"), "notes", notes()));
        try (var session = agent.session) {
            agent.turn();
            List<String> names = agent.llm.requests().getFirst().tools().stream().map(ToolSpec::name).toList();
            assertTrue(names.contains("mcp__notes__list_notes"), names.toString());
            assertTrue(names.stream().noneMatch(name -> name.contains("broken")));
        }
    }
}
