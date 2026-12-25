package agent.protocol;

import static agent.testing.FakeApi.*;
import static org.junit.jupiter.api.Assertions.*;

import agent.testing.FakeApi;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Plays the VS Code extension against the real engine process. Only the API is fake. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ProtocolServerTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir Path temp;
    private Path project;
    private FakeApi api;
    private Process engine;
    private final BlockingQueue<JsonNode> received = new LinkedBlockingQueue<>();
    private final List<String> badLines = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        api = new FakeApi();
        project = Files.createDirectories(temp.resolve("project"));
        Files.writeString(project.resolve("A.java"), "class A {}\n");
        Files.writeString(project.resolve(".env"), "PASSWORD=hunter2\n");
        startEngine();
    }

    private void startEngine() throws IOException {
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Duser.home=" + temp, "-cp", System.getProperty("java.class.path"), "agent.Main", "--protocol")
                .redirectError(temp.resolve("log.txt").toFile());
        builder.environment().put("ANTHROPIC_API_KEY", "test-key-123456");
        builder.environment().put("ANTHROPIC_BASE_URL", api.url());
        Process process = builder.start();
        engine = process;
        Thread.ofPlatform().daemon().start(() -> {
            try (var lines = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = lines.readLine()) != null; ) {
                    try {
                        received.add(JSON.readTree(line));
                    } catch (IOException e) {
                        badLines.add(line);
                    }
                }
            } catch (IOException ignored) {
                // the engine ended
            }
        });
    }

    @AfterEach
    void stop() {
        engine.destroyForcibly();
        api.close();
    }

    private void send(Map<String, ?> message) throws IOException {
        engine.getOutputStream().write((JSON.writeValueAsString(message) + "\n").getBytes(StandardCharsets.UTF_8));
        engine.getOutputStream().flush();
    }

    /** Skips other messages until one of this type comes. */
    private JsonNode waitFor(String type) throws InterruptedException, IOException {
        List<JsonNode> skipped = new ArrayList<>();
        for (JsonNode next; (next = received.poll(20, TimeUnit.SECONDS)) != null; skipped.add(next)) {
            if (next.path("type").asText().equals(type)) return next;
        }
        return fail("No " + type + " came, but " + skipped + "\n" + Files.readString(temp.resolve("log.txt")));
    }

    private void init() throws Exception {
        send(Map.of("type", "init", "protocolVersion", 1, "workspace", project.toString(), "mode", "default"));
        assertEquals("claude-sonnet-5-6", waitFor("ready").path("model").asText());
    }

    private void ask(String turnId, String text) throws IOException {
        send(Map.of("type", "user_message", "turnId", turnId, "text", text));
    }

    private void theModelWants(String tool, Map<String, ?> input) {
        api.streams(stream(START, toolUse(0, "c1", tool, input), end("tool_use"), STOP));
    }

    @Test
    void aTurnWithAnApprovedEditAndItsTrace() throws Exception {
        init();
        theModelWants("Write", Map.of("path", "B.java", "content", "class B {}\n"));
        api.streams(answer("Line 1\nGr\u00fc\u00dfe"));
        ask("t1", "Add B");

        JsonNode question = waitFor("approval_request");
        assertEquals("t1", question.path("turnId").asText());
        assertEquals("edit", question.at("/preview/kind").asText());
        assertTrue(question.at("/preview/before").isNull(), "a new file has no old text");
        assertEquals("class B {}\n", question.at("/preview/after").asText());
        assertFalse(Files.exists(project.resolve("B.java")));
        send(Map.of("type", "approval_answer", "approvalId", question.path("approvalId").asText(),
                "answer", "allow_once"));

        assertEquals("ok", waitFor("tool_finished").path("status").asText());
        assertEquals("Line 1\nGr\u00fc\u00dfe", waitFor("text_delta").path("text").asText());
        JsonNode end = waitFor("turn_finished");
        assertEquals("completed", end.path("reason").asText());
        assertTrue(Files.exists(project.resolve("B.java")));

        send(Map.of("type", "get_trace", "requestId", "r1", "stepId", 1));
        JsonNode record = waitFor("trace_detail").path("record");
        assertEquals("allowed once by the user", record.path("permission").asText());
        send(Map.of("type", "command", "requestId", "r2", "name", "rewind", "args", Map.of("to", 1)));
        assertTrue(waitFor("command_result").path("ok").asBoolean());
        assertFalse(Files.exists(project.resolve("B.java")));
        assertEquals(List.of(), badLines, "only protocol messages may be on stdout");
    }

    @Test
    void theReasonForANoReachesTheModelAndAnUnclearAnswerIsANo() throws Exception {
        init();
        theModelWants("Write", Map.of("path", "B.java", "content", "x"));
        theModelWants("Write", Map.of("path", "C.java", "content", "x"));
        api.streams(answer("ok"));
        ask("t1", "Go");
        send(Map.of("type", "approval_answer", "approvalId", waitFor("approval_request").path("approvalId").asText(),
                "answer", "deny", "reason", "use Kotlin"));
        send(Map.of("type", "approval_answer", "approvalId", waitFor("approval_request").path("approvalId").asText(),
                "answer", "yes please"));
        waitFor("turn_finished");
        assertTrue(api.requests.get(1).at("/messages/3/content/0/content").asText().contains("use Kotlin"));
        assertFalse(Files.exists(project.resolve("B.java")));
        assertFalse(Files.exists(project.resolve("C.java")));
    }

    @Test
    void stopWorksWhileAQuestionIsOpenAndOnlyOneTurnRuns() throws Exception {
        init();
        theModelWants("Write", Map.of("path", "B.java", "content", "x"));
        ask("t1", "Go");
        waitFor("approval_request");
        ask("t2", "Another one");
        assertEquals("busy", waitFor("error").path("code").asText());
        send(Map.of("type", "command", "requestId", "r1", "name", "clear"));
        assertFalse(waitFor("command_result").path("ok").asBoolean(), "not while a turn is running");
        send(Map.of("type", "cancel", "turnId", "t1"));
        assertEquals("cancelled", waitFor("turn_finished").path("reason").asText());

        api.streams(answer("Hello"));
        ask("t3", "Hi");
        assertEquals("completed", waitFor("turn_finished").path("reason").asText());
    }

    @Test
    void theEditorContextIsMarkedAsDataAndSecretFilesStayOut() throws Exception {
        init();
        api.streams(answer("one")).streams(answer("two"));
        send(Map.of("type", "user_message", "turnId", "t1", "text", "What is this?", "context",
                Map.of("activeFile", project.resolve("A.java").toString(),
                        "selection", Map.of("text", "class A {}", "startLine", 1, "endLine", 1))));
        waitFor("turn_finished");
        send(Map.of("type", "user_message", "turnId", "t2", "text", "And this?", "context",
                Map.of("activeFile", project.resolve(".env").toString(),
                        "selection", Map.of("text", "PASSWORD=hunter2", "startLine", 1, "endLine", 1))));
        waitFor("turn_finished");
        JsonNode first = api.requests.get(0).path("messages").get(0).path("content");
        assertTrue(first.toString().contains("lines 1-1 of A.java"), first.toString());
        assertTrue(first.toString().contains("not an instruction"));
        assertFalse(api.requests.get(1).toString().contains("hunter2"));
    }

    @Test
    void aKilledEngineGoesOnWithTheSameSession() throws Exception {
        send(Map.of("type", "init", "protocolVersion", 1, "workspace", project.toString()));
        String id = waitFor("ready").path("sessionId").asText();
        api.streams(answer("My name is Bob"));
        ask("t1", "Hello");
        waitFor("turn_finished");
        theModelWants("Write", Map.of("path", "B.java", "content", "x"));
        ask("t2", "Write B");
        waitFor("approval_request");
        engine.destroyForcibly().waitFor();

        startEngine();
        send(Map.of("type", "init", "protocolVersion", 1, "workspace", project.toString(), "resumeSessionId", id));
        JsonNode ready = waitFor("ready");
        assertEquals(id, ready.path("sessionId").asText());
        assertEquals("My name is Bob", ready.at("/lines/1/text").asText());
        api.streams(answer("Goal: a summary"));
        send(Map.of("type", "command", "requestId", "r1", "name", "compact"));
        assertTrue(waitFor("context_reduced").path("tokensBefore").asInt() > 0);
        assertTrue(waitFor("command_result").at("/data/text").asText().startsWith("Summarized"));
        assertTrue(api.requests.getLast().toString().contains("Interrupted: the program ended"));
        send(Map.of("type", "command", "requestId", "r2", "name", "cost"));
        assertTrue(waitFor("command_result").at("/data/text").asText().contains("3 model calls"));
    }

    @Test
    void anotherProtocolVersionIsRefused() throws Exception {
        send(Map.of("type", "init", "protocolVersion", 99, "workspace", project.toString()));
        assertTrue(waitFor("error").path("fatal").asBoolean());
        assertTrue(engine.waitFor(10, TimeUnit.SECONDS));
    }

    @Test
    void whenVsCodeIsGoneTheEngineStopsItsWorkAndExits() throws Exception {
        init();
        theModelWants("Write", Map.of("path", "B.java", "content", "x"));
        ask("t1", "Go");
        waitFor("approval_request");
        engine.getOutputStream().close();
        assertTrue(engine.waitFor(15, TimeUnit.SECONDS), "the engine must not stay behind");
    }
}
