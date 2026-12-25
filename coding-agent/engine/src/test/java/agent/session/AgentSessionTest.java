package agent.session;

import static agent.testing.FakeLlmClient.call;
import static org.junit.jupiter.api.Assertions.*;

import agent.message.Block;
import agent.message.Msg;
import agent.testing.TestAgent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentSessionTest {

    @TempDir Path temp;
    private TestAgent agent;

    @BeforeEach
    void setUp() throws IOException {
        agent = new TestAgent(temp, TestAgent.ALLOW_ALL);
        agent.write("a.txt", "v0");
    }

    private static Block.ToolUse edit(String oldText, String newText) {
        return call("e" + newText, "Edit", Map.of("path", "a.txt", "oldText", oldText, "newText", newText));
    }

    private static final Block.ToolUse READ = call("r", "Read", Map.of("path", "a.txt"));

    @Test
    void rewindRestoresFilesAndConversation() throws Exception {
        agent.turn(READ, edit("v0", "v1"));
        agent.turn(edit("v1", "v2"), edit("v2", "v3"), call("w", "Write", Map.of("path", "new.txt", "content", "x")));
        agent.turn(edit("v3", "v4"));

        Checkpoints.Restored result = agent.session.rewind(2);
        assertEquals("v1", agent.read("a.txt"));
        assertFalse(Files.exists(agent.project.resolve("new.txt")), "a file the agent created goes away again");
        assertEquals(List.of("a.txt", "new.txt"), result.restored());
        assertEquals(List.of(), result.kept());
        assertEquals(1, agent.session.requests().size());

        int messagesInFirstTurn = 6; // request, call, result, call, result, answer
        var results = agent.turn(edit("v1", "v9"));
        assertTrue(results.getFirst().text().contains("Read a.txt first"), "it no longer remembers the content");
        long messages = agent.llm.requests().getLast().messages().stream().filter(m -> !(m instanceof Msg.Reminder)).count();
        assertEquals(messagesInFirstTurn + 3, messages);

        agent.session.rewind(1);
        assertEquals("v0", agent.read("a.txt"));
    }

    @Test
    void rewindNeverOverwritesYourOwnWork() throws Exception {
        agent.turn(READ, edit("v0", "v1"));
        agent.write("a.txt", "v1 and your own work");
        Checkpoints.Restored result = agent.session.rewind(1);
        assertEquals("v1 and your own work", agent.read("a.txt"));
        assertEquals(1, result.kept().size());
        assertTrue(result.kept().getFirst().contains("copy"), "must say where the old version is");
    }

    @Test
    void rewindNeedsAValidNumber() {
        assertThrows(IllegalArgumentException.class, () -> agent.session.rewind(1));
    }
}
