package agent.tools;

import static agent.testing.FakeLlmClient.call;
import static org.junit.jupiter.api.Assertions.*;

import agent.message.Block;
import agent.testing.Permissions;
import agent.testing.TestAgent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Edit and Write on real files. */
class FileChangeToolsTest {

    @TempDir Path temp;
    private TestAgent agent;

    @BeforeEach
    void setUp() throws IOException {
        agent = new TestAgent(temp, Permissions.allowAll());
        agent.write("a.txt", "one\ntwo\ntwo\nthree\n");
    }

    private static Block.ToolUse read(String path) {
        return call("r" + path, "Read", Map.of("path", path));
    }

    private static Block.ToolUse edit(String path, String oldText, String newText) {
        return call("e" + oldText.hashCode(), "Edit", Map.of("path", path, "oldText", oldText, "newText", newText));
    }

    private static Block.ToolUse write(String path, String content) {
        return call("w" + content.hashCode(), "Write", Map.of("path", path, "content", content));
    }

    private void fails(String expectedHint, Block.ToolUse... calls) {
        Block.ToolResult last = agent.turn(calls).getLast();
        assertTrue(last.isError(), "should fail but was: " + last.text());
        assertTrue(last.text().contains(expectedHint), last.text());
    }

    @Test
    void replacesTextThatAppearsOnceAndCanGoOnWithoutReadingAgain() throws Exception {
        var results = agent.turn(read("a.txt"), edit("a.txt", "one", "1"), edit("a.txt", "three\n", ""));
        assertTrue(results.stream().noneMatch(Block.ToolResult::isError), results.toString());
        assertEquals("1\ntwo\ntwo\n", agent.read("a.txt"));
    }

    @Test
    void explainsWhyAnEditIsNotPossible() throws Exception {
        fails("Read a.txt first", edit("a.txt", "one", "1"));
        fails("appears 2 times", read("a.txt"), edit("a.txt", "two", "2"));
        fails("was not found", read("a.txt"), edit("a.txt", "four", "4"));
        fails("the same", read("a.txt"), edit("a.txt", "one", "one"));
        fails("Use Glob", edit("b.txt", "one", "1"));
        assertEquals("one\ntwo\ntwo\nthree\n", agent.read("a.txt"));
    }

    @Test
    void refusesAFileThatChangedSinceItWasRead() throws Exception {
        agent.turn(read("a.txt"));
        agent.write("a.txt", "one\nyour own work\n");
        fails("has changed since you read it", edit("a.txt", "one", "1"));
        fails("has changed since you read it", write("a.txt", "new"));
        assertEquals("one\nyour own work\n", agent.read("a.txt"));
    }

    @Test
    void writeNeedsToHaveSeenTheWholeFile() throws Exception {
        fails("Read a.txt first", write("a.txt", "new"));
        fails("only seen a part", call("r1", "Read", Map.of("path", "a.txt", "limit", 2)), write("a.txt", "new"));
        var results = agent.turn(call("r2", "Read", Map.of("path", "a.txt", "offset", 3)), write("a.txt", "new"));
        assertFalse(results.getLast().isError(), "both parts together are the whole file: " + results);
        assertEquals("new", agent.read("a.txt"));
    }

    @Test
    void writeCreatesFilesAndFolders() throws Exception {
        assertFalse(agent.turn(write("x/y/new.txt", "hi")).getFirst().isError());
        assertEquals("hi", agent.read("x/y/new.txt"));
    }

    @Test
    void keepsWindowsLineEnds() throws Exception {
        agent.write("win.txt", "one\r\ntwo\r\n");
        agent.turn(read("win.txt"), edit("win.txt", "one\ntwo", "1\n2\n3"));
        assertEquals("1\r\n2\r\n3\r\n", agent.read("win.txt"));
        agent.turn(write("win.txt", "a\nb\n"));
        assertEquals("a\r\nb\r\n", agent.read("win.txt"));
    }

    @Test
    void doesNotDamageFilesInAnotherEncoding() throws Exception {
        byte[] latin1 = {'n', 'a', (byte) 0xEF, 'v', 'e', '\n'};
        Files.write(agent.project.resolve("old.txt"), latin1);
        fails("not a UTF-8", read("old.txt"), edit("old.txt", "n", "N"));
        assertArrayEquals(latin1, Files.readAllBytes(agent.project.resolve("old.txt")));
    }

    @Test
    void doesNotReplaceARealSecretWithItsPlaceholder() throws Exception {
        agent.write("app.yml", "name: x\nkey: top-secret-value\n");
        var results = agent.turn(read("app.yml"), write("app.yml", "name: y\nkey: [REDACTED]\n"));
        assertTrue(results.getFirst().text().contains("[REDACTED]"));
        assertTrue(results.getLast().text().contains("destroy the real value"), results.getLast().text());
        agent.turn(edit("app.yml", "name: x", "name: y"));
        assertEquals("name: y\nkey: top-secret-value\n", agent.read("app.yml"));
    }
}
