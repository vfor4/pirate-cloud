package agent.protocol;

import agent.background.BackgroundTask;
import agent.background.Discard;
import agent.background.TaskManager;
import agent.background.TaskStore;
import agent.trace.FileTracer;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Background tasks for the VS Code extension: one JSON message per line, see docs/protocol.md. It also shows tasks that
 * another window is running, because the state of all tasks is on disk.
 */
public final class TaskServer {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final BufferedReader in;
    private final PrintStream out;
    private final Path home;
    private final TaskStore store;
    private final TaskManager manager;
    private JsonNode lastList;

    public TaskServer(BufferedReader in, PrintStream out, Path home, TaskManager manager) {
        this.in = in;
        this.out = out;
        this.home = home;
        this.store = new TaskStore(home);
        this.manager = manager;
    }

    /** Returns when the other side closes the connection. */
    public void run() throws IOException, InterruptedException {
        Thread worker = Thread.ofPlatform().start(() -> {
            try {
                while (true) {
                    manager.tick();
                    sendList();
                    Thread.sleep(1_000);
                }
            } catch (InterruptedException e) {
                // the end
            }
        });
        for (String line; (line = in.readLine()) != null; ) {
            if (line.isBlank()) continue;
            String requestId = "";
            try {
                JsonNode message = JSON.readTree(line);
                requestId = message.path("requestId").asText();
                send(JSON.createObjectNode().put("type", "task_result").put("requestId", requestId).put("ok", true)
                        .set("data", handle(message)));
            } catch (Discard.NeedsConfirmation question) {
                send(failure(requestId, question.getMessage()).put("needsConfirmation", true));
            } catch (JsonProcessingException e) {
                send(failure(requestId, "Not valid JSON"));
            } catch (IOException | RuntimeException e) {
                send(failure(requestId, e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        }
        worker.interrupt();
        manager.close();
    }

    private JsonNode handle(JsonNode message) throws IOException, InterruptedException {
        String id = message.path("id").asText();
        ObjectNode data = JSON.createObjectNode();
        switch (message.path("type").asText()) {
            case "add_task" -> data.put("id",
                    store.add(Path.of(message.path("project").asText()), message.path("text").asText()).id());
            case "cancel_task" -> store.requestCancel(id);
            case "discard_task" -> Discard.run(home, id, message.path("confirmed").asBoolean(false));
            case "get_steps" -> {
                var steps = data.putArray("steps");
                Path file = trace(id);
                if (!Files.exists(file)) return data; // the agent has not started yet
                int number = 0;
                try (var lines = Files.lines(file)) {
                    for (String line : (Iterable<String>) lines::iterator) {
                        steps.add(TraceHeadline.of(number++, JSON.readTree(line)));
                    }
                } catch (JsonProcessingException e) {
                    // The agent is just writing the last line. The next look will have it.
                }
            }
            case "get_step" -> data.set("record", FileTracer.read(trace(id), message.path("stepId").asInt()));
            default -> throw new IllegalArgumentException("Unknown message");
        }
        return data;
    }

    private Path trace(String id) {
        store.folder(id); // refuses an id that would lead somewhere else
        return home.resolve("traces").resolve(id + ".jsonl");
    }

    private void sendList() {
        List<BackgroundTask> tasks;
        try {
            tasks = store.list();
        } catch (IOException e) {
            return; // the next look will tell
        }
        ObjectNode message = JSON.createObjectNode().put("type", "tasks").put("active", manager.isActive())
                .put("problem", manager.problem());
        var list = message.putArray("tasks");
        for (BackgroundTask task : tasks) {
            ObjectNode entry = list.addObject().put("id", task.id()).put("project", task.project()).put("text", task.text())
                    .put("state", task.state().name().toLowerCase()).put("note", task.note())
                    .put("costUsd", task.costUsd()).put("branch", task.branch()).put("schedule", task.schedule());
            if (task.folder() != null) entry.put("workspace", task.folder());
            Path report = store.folder(task.id()).resolve(TaskStore.REPORT);
            Path diff = store.folder(task.id()).resolve(TaskStore.DIFF);
            if (task.isOver() && Files.exists(report)) entry.put("report", report.toString());
            if (task.isOver() && Files.exists(diff)) entry.put("diff", diff.toString());
        }
        if (message.equals(lastList)) return;
        lastList = message;
        send(message);
    }

    private static ObjectNode failure(String requestId, String text) {
        return JSON.createObjectNode().put("type", "task_result").put("requestId", requestId).put("ok", false)
                .put("message", text);
    }

    private synchronized void send(JsonNode message) {
        out.print(message + "\n");
        out.flush();
    }
}
