package agent.protocol;

import static org.junit.jupiter.api.Assertions.*;

import agent.background.TaskManager;
import agent.background.TaskStore;
import agent.config.Config;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** What VS Code sees of the background tasks. Without Docker, so every task waits. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class TaskServerTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir Path temp;
    private PrintStream requests;
    private BufferedReader answers;
    private Thread server;

    @BeforeEach
    void setUp() throws Exception {
        Config config = Config.load(null);
        var manager = new TaskManager(temp, config, (model, tracer) -> null, null, Clock.systemDefaultZone());
        var in = new PipedInputStream(100_000);
        requests = new PrintStream(new PipedOutputStream(in), true, StandardCharsets.UTF_8);
        var out = new PipedInputStream(100_000);
        var toUs = new PrintStream(new PipedOutputStream(out), true, StandardCharsets.UTF_8);
        answers = new BufferedReader(new InputStreamReader(out, StandardCharsets.UTF_8));
        var taskServer = new TaskServer(
                new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)), toUs, temp, manager);
        server = Thread.ofPlatform().start(() -> {
            try {
                taskServer.run();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    @AfterEach
    void stop() throws Exception {
        requests.close();
        server.join();
    }

    private JsonNode ask(String type, Map<String, ?> fields) throws Exception {
        var message = new HashMap<String, Object>(fields);
        message.put("type", type);
        message.put("requestId", type);
        requests.println(JSON.writeValueAsString(message));
        while (true) {
            JsonNode answer = JSON.readTree(answers.readLine());
            if (answer.path("requestId").asText().equals(type)) return answer;
        }
    }

    private JsonNode taskInState(String state) throws Exception {
        while (true) {
            JsonNode task = JSON.readTree(answers.readLine()).path("tasks").path(0);
            if (task.path("state").asText().equals(state) && !task.path("note").asText().isEmpty()) return task;
        }
    }

    @Test
    void addsCancelsAndDiscardsATask() throws Exception {
        JsonNode added = ask("add_task", Map.of("project", temp.toString(), "text", "Fix it"));
        String id = added.path("data").path("id").asText();
        JsonNode task = taskInState("queued");
        assertEquals("Fix it", task.path("text").asText());
        assertTrue(task.path("note").asText().contains("Docker is not installed"), task.toString());
        assertFalse(task.has("report") || task.has("diff"));

        assertFalse(ask("discard_task", Map.of("id", id)).path("ok").asBoolean(), "not over yet");
        assertTrue(ask("cancel_task", Map.of("id", id)).path("ok").asBoolean());
        taskInState("cancelled");
        assertTrue(ask("discard_task", Map.of("id", id)).path("ok").asBoolean());
    }

    @Test
    void showsTheStepsForTheInspector() throws Exception {
        Files.createDirectories(temp.resolve("traces"));
        Files.writeString(temp.resolve("traces/abc.jsonl"), """
                {"type":"model_call","millis":5,"costUsd":0.1,"response":{"stop_reason":"tool_use"}}
                {"type":"tool_call","tool":"Read","permission":"mode","status":"OK","millis":2}
                {"type":"model_call","mill"""); // still being written
        JsonNode steps = ask("get_steps", Map.of("id", "abc")).path("data").path("steps");
        assertEquals(2, steps.size(), steps.toString());
        assertEquals("Read, mode", steps.get(1).path("title").asText());
        JsonNode step = ask("get_step", Map.of("id", "abc", "stepId", 1));
        assertEquals("Read", step.path("data").path("record").path("tool").asText());
        assertEquals(0, ask("get_steps", Map.of("id", "other")).path("data").path("steps").size());
    }

    @Test
    void refusesWhatMakesNoSense() throws Exception {
        assertFalse(ask("get_step", Map.of("id", "../../secret", "stepId", 0)).path("ok").asBoolean());
        assertFalse(ask("discard_task", Map.of("id", "nope")).path("ok").asBoolean());
        assertFalse(ask("add_task", Map.of("project", temp.toString(), "text", " ")).path("ok").asBoolean());
        assertFalse(ask("something", Map.of()).path("ok").asBoolean());
        assertTrue(new TaskStore(temp).list().isEmpty());
    }
}
