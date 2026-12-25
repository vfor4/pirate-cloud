package agent.config;

import static agent.testing.FakeLlmClient.call;
import static org.junit.jupiter.api.Assertions.*;

import agent.llm.LlmRequest;
import agent.testing.TestAgent;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** An eval is only fair if a switch changes exactly the thing it is named after. */
class FeaturesTest {

    @TempDir Path temp;

    private record Seen(LlmRequest request, String error) {}

    private Seen with(String features) throws Exception {
        var agent = new TestAgent(temp, TestAgent.ALLOW_ALL, "{\"features\": " + features + "}", null);
        String error = agent.turn(call("c1", "Read", Map.of("path", "missing.txt"))).getFirst().text();
        agent.session.close();
        return new Seen(agent.llm.requests().getFirst(), error);
    }

    private static boolean hasTaskList(Seen seen) {
        return seen.request().tools().stream().anyMatch(tool -> tool.name().equals("TodoWrite"));
    }

    private static int length(Seen seen) {
        return seen.request().tools().toString().length();
    }

    @Test
    void eachSwitchChangesOnlyItsOwnPart() throws Exception {
        Seen normal = with("{}");
        assertTrue(hasTaskList(normal) && normal.request().system().contains("TodoWrite"));
        assertTrue(normal.error().contains("Use Glob to find it"));

        Seen noList = with("{\"taskList\": false}");
        assertFalse(hasTaskList(noList));
        assertFalse(noList.request().system().contains("TodoWrite"), "never mention a tool that is not there");
        assertEquals(normal.error(), noList.error());

        Seen vague = with("{\"toolDescriptions\": false}");
        assertTrue(length(vague) < length(normal) / 3, length(vague) + " of " + length(normal));
        assertEquals("Reads one text file and returns it with line numbers.",
                vague.request().tools().getFirst().description());
        assertTrue(vague.request().tools().toString().contains("\"required\":[\"path\"]"), "it must still be usable");
        assertEquals(normal.request().system(), vague.request().system());

        Seen unhelpful = with("{\"helpfulErrors\": false}");
        assertEquals("Error: the call failed.", unhelpful.error());
        assertEquals(normal.request().tools(), unhelpful.request().tools());
    }
}
