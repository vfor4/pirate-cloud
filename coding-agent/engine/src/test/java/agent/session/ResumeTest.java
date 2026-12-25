package agent.session;

import static agent.testing.FakeLlmClient.call;
import static org.junit.jupiter.api.Assertions.*;

import agent.loop.CancelToken;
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

class ResumeTest {

    @TempDir Path temp;
    private TestAgent agent;

    @BeforeEach
    void setUp() throws IOException {
        agent = new TestAgent(temp, TestAgent.ALLOW_ALL);
        agent.write("a.txt", "v0");
    }

    private static final Block.ToolUse READ = call("r", "Read", Map.of("path", "a.txt"));

    private static Block.ToolUse edit(String oldText, String newText) {
        return call("e" + newText, "Edit", Map.of("path", "a.txt", "oldText", oldText, "newText", newText));
    }

    private Path transcript() {
        return agent.home.resolve("sessions").resolve(agent.session.id()).resolve("transcript.jsonl");
    }

    private TestAgent resume() throws IOException {
        agent.session.close();
        return new TestAgent(temp, TestAgent.ALLOW_ALL, null, agent.session.id());
    }

    private static List<Msg> lastRequest(TestAgent agent) {
        return agent.llm.requests().getLast().messages();
    }

    @Test
    void aResumedSessionSendsExactlyTheSameHistory() throws Exception {
        agent.turn(READ, edit("v0", "v1"));
        agent.turn(edit("v1", "v2"), call("t", "TodoWrite",
                Map.of("items", List.of(Map.of("text", "x", "status", "pending")))));
        List<Msg> before = lastRequest(agent);
        TestAgent later = resume();
        later.turn();
        assertEquals(before, lastRequest(later).subList(0, before.size()));

        assertEquals(List.of("Go", "Go", "Go"), later.session.requests());
        assertEquals("done", later.session.lines().get(1).text());
        assertEquals(1, later.session.todos().size());
        assertEquals(agent.session.costUsd() + 0.01, later.session.costUsd(), 1e-9);

        assertEquals(List.of("a.txt"), later.session.rewind(2).restored());
        assertEquals("v1", later.read("a.txt"), "the copies of the old run still work");
        assertEquals(List.of(), later.session.todos());
    }

    @Test
    void rewindSummaryAndClearAreReplayedToo() throws Exception {
        agent.turn(READ, edit("v0", "v1"));
        agent.turn(edit("v1", "v2"));
        agent.session.rewind(2);
        agent.llm.says("Goal: a summary");
        agent.session.compact(new CancelToken());
        agent.turn();
        List<Msg> before = lastRequest(agent);
        TestAgent later = resume();
        later.turn();
        assertEquals(before, lastRequest(later).subList(0, before.size()));
        later.session.rewind(1); // to a point before the summary
        assertEquals("v0", later.read("a.txt"));

        later.session.clear();
        later.session.close();
        TestAgent third = new TestAgent(temp, TestAgent.ALLOW_ALL, null, agent.session.id());
        assertEquals(List.of(), third.session.requests());
        third.turn();
        assertEquals(2, lastRequest(third).size());
    }

    @Test
    void afterACrashInTheMiddleOfAToolTheSessionStillWorks() throws Exception {
        agent.turn(READ, edit("v0", "v1"));
        agent.session.close();
        List<String> lines = Files.readAllLines(transcript());
        int lastCall = 0;
        for (int i = 0; i < lines.size(); i++) if (lines.get(i).contains("\"tool_use\"")) lastCall = i;
        // The call is there, its result is not, and the last line was cut in half.
        Files.writeString(transcript(), String.join("\n", lines.subList(0, lastCall + 1)) + "\n{\"type\":\"mess");

        for (int start = 1; start <= 2; start++) { // the second start must read what the first one added
            TestAgent later = resume();
            later.turn();
            assertTrue(lastRequest(later).toString().contains("Interrupted: the program ended while this ran"));
            later.session.close();
        }
    }

    @Test
    void afterAnUpdateOfTheProgramOldThinkingIsLeftOut() throws Exception {
        agent.turn(READ);
        agent.session.close();
        String text = Files.readString(transcript());
        Files.writeString(transcript(), text.replaceFirst("\"fingerprint\":\"[^\"]+\"", "\"fingerprint\":\"old\""));
        TestAgent later = resume();
        later.turn();
        var answers = lastRequest(later).stream().filter(Msg.Assistant.class::isInstance)
                .map(message -> ((Msg.Assistant) message).raw().toString()).toList();
        assertEquals(2, answers.size());
        assertFalse(answers.toString().contains("signature"), answers.toString());
        assertTrue(answers.getFirst().contains("tool_use"));
    }

    @Test
    void twoWindowsCannotUseTheSameSession() {
        agent.turn();
        var error = assertThrows(IOException.class,
                () -> new TestAgent(temp, TestAgent.ALLOW_ALL, null, agent.session.id()));
        assertTrue(error.getMessage().contains("already open"));
    }

    @Test
    void listsOnlySessionsOfThisProjectThatHaveARequest() throws Exception {
        agent.turn();
        new TestAgent(temp, TestAgent.ALLOW_ALL); // nothing asked yet
        var store = new SessionStore(agent.home);
        assertEquals(List.of(new SessionStore.Entry(agent.session.id(), "Go")), store.list(agent.project));
        assertEquals(List.of(), store.list(temp));
        assertThrows(IllegalArgumentException.class, () -> store.folder("../../other"));
    }
}
