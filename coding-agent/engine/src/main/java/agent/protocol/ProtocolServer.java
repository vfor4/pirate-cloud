package agent.protocol;

import agent.AgentFactory;
import agent.config.Config;
import agent.llm.CancelledException;
import agent.llm.Usage;
import agent.loop.CancelToken;
import agent.permission.ApprovalRequest;
import agent.permission.Approver;
import agent.permission.Mode;
import agent.session.AgentSession;
import agent.session.EditorContext;
import agent.session.SessionStore;
import agent.tools.ToolStatus;
import agent.trace.FileTracer;
import agent.trace.TraceEntry;
import agent.ui.AgentEvent;
import agent.ui.EventSink;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Connects one session with the VS Code extension: one JSON message per line, see docs/protocol.md.
 *
 * <p>This thread only reads. Turns run in their own thread, because a stop or an answer to a question must get
 * through while a turn is running.
 */
public final class ProtocolServer implements EventSink, Approver {

    public static final int VERSION = 1;

    public interface SessionOpener {
        AgentSession open(AgentFactory.Setup setup) throws IOException;
    }

    /** A turn that is running now. */
    private record Running(String turnId, CancelToken cancel, Thread thread) {}

    private static final ObjectMapper JSON = new ObjectMapper();

    private final BufferedReader in;
    private final PrintStream out;
    private final SessionOpener opener;
    private final AtomicInteger approvalCount = new AtomicInteger();
    private final Map<String, CompletableFuture<Answer>> openQuestions = new ConcurrentHashMap<>();

    private AgentSession session;
    private Commands commands;
    private Path traceFile;
    private Config config;
    private volatile Running running;
    private double turnCost;
    private double sessionCost;
    private volatile long contextTokens;

    public ProtocolServer(BufferedReader in, PrintStream out, SessionOpener opener) {
        this.in = in;
        this.out = out;
        this.opener = opener;
    }

    /** Returns when the other side closes the connection. */
    public void run() throws IOException {
        for (String line; (line = in.readLine()) != null; ) {
            if (line.isBlank()) continue;
            try {
                handle(JSON.readTree(line));
            } catch (JsonProcessingException e) {
                error("bad_message", "Not valid JSON", false);
            } catch (IOException | RuntimeException e) {
                error("failed", describe(e), session == null);
                if (session == null) return;
            }
        }
        // VS Code is gone. Stop the work, so that no command keeps running without anyone watching.
        Running turn = running;
        if (turn != null) {
            turn.cancel().cancel();
            try {
                turn.thread().join(10_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ---- from the extension ----

    private void handle(JsonNode message) throws IOException {
        String type = message.path("type").asText();
        if (session == null && !type.equals("init")) {
            error("not_ready", "The first message must be init", false);
            return;
        }
        switch (type) {
            case "init" -> init(message);
            case "user_message" -> startTurn(message);
            case "approval_answer" -> answer(message);
            case "cancel" -> {
                Running turn = running;
                if (turn != null && turn.turnId().equals(message.path("turnId").asText())) turn.cancel().cancel();
            }
            case "set_mode" -> session.setMode(Mode.parse(message.path("mode").asText()));
            case "command" -> command(message);
            case "get_trace" -> send(object("trace_detail")
                    .put("requestId", message.path("requestId").asText())
                    .put("stepId", message.path("stepId").asInt())
                    .set("record", FileTracer.read(traceFile, message.path("stepId").asInt())));
            default -> {} // a newer extension may know more than we do
        }
    }

    private void init(JsonNode message) throws IOException {
        if (session != null) throw new IllegalStateException("init was already sent");
        if (message.path("protocolVersion").asInt() != VERSION) {
            throw new IllegalArgumentException("The engine speaks protocol version " + VERSION
                    + ". Extension and engine do not belong together.");
        }
        Path home = AgentFactory.defaultHome();
        config = Config.load(message.hasNonNull("config") ? Path.of(message.get("config").asText()) : null);
        Path workspace = Path.of(message.path("workspace").asText()).toRealPath();
        String resume = message.hasNonNull("resumeSessionId") ? message.get("resumeSessionId").asText() : null;
        session = opener.open(new AgentFactory.Setup(config, workspace, home,
                Mode.parse(message.path("mode").asText("default")), List.of(), this, this, this::traced, resume));
        commands = new Commands(session, new SessionStore(home), workspace);
        traceFile = home.resolve("traces").resolve(session.id() + ".jsonl");
        sessionCost = session.costUsd();
        send(object("ready").put("protocolVersion", VERSION).put("sessionId", session.id())
                .put("model", config.models().main()).put("mode", session.mode().toString())
                .put("resumed", resume != null)
                .set("lines", JSON.valueToTree(session.lines())));
        if (!session.todos().isEmpty()) emit(new AgentEvent.TodosChanged(session.todos()));
    }

    private void startTurn(JsonNode message) {
        String turnId = message.path("turnId").asText();
        if (running != null) {
            error("busy", "A turn is still running", false);
            return;
        }
        String text = message.path("text").asText();
        EditorContext context = EditorContext.parse(message.path("context"));
        var cancel = new CancelToken();
        turnCost = 0;
        Thread thread = Thread.ofPlatform().unstarted(() -> {
            try {
                session.runTurn(text, context, cancel);
            } catch (RuntimeException | Error e) {
                running = null;
                error("crashed", describe(e), false);
                send(object("turn_finished").put("turnId", turnId).put("reason", "error").put("text", describe(e))
                        .put("steps", 0).put("costUsd", turnCost));
            }
        });
        running = new Running(turnId, cancel, thread);
        thread.start();
    }

    private void answer(JsonNode message) {
        var question = openQuestions.remove(message.path("approvalId").asText());
        if (question == null) return; // too late, for example after a stop
        question.complete(switch (message.path("answer").asText()) {
            case "allow_once" -> new AllowOnce();
            case "allow_always" -> new AllowAlways();
            default -> new Deny(message.path("reason").asText("")); // anything unclear is a no
        });
    }

    private void command(JsonNode message) {
        String requestId = message.path("requestId").asText();
        ObjectNode result = object("command_result").put("requestId", requestId);
        if (running != null) {
            send(result.put("ok", false).put("message", "Stop the running turn first."));
            return;
        }
        String name = message.path("name").asText();
        var cancel = new CancelToken();
        Runnable work = () -> {
            ObjectNode answer;
            try {
                JsonNode data = commands.run(name, message.path("args"), cancel);
                answer = result.put("ok", true).set("data", data);
            } catch (CancelledException e) {
                answer = result.put("ok", false).put("message", "Stopped. Nothing was changed.");
            } catch (IOException | RuntimeException e) {
                answer = result.put("ok", false).put("message", describe(e));
            }
            running = null;
            send(answer);
        };
        if (!name.equals("compact")) {
            work.run();
            return;
        }
        // Calls the model, so like a turn it must not block this thread. "cancel" with the requestId stops it.
        turnCost = 0;
        Thread thread = Thread.ofPlatform().unstarted(work);
        running = new Running(requestId, cancel, thread);
        thread.start();
    }

    // ---- to the extension ----

    @Override
    public void emit(AgentEvent event) {
        Running turn = running;
        String turnId = turn == null ? "" : turn.turnId();
        switch (event) {
            case AgentEvent.TextDelta(String text) -> send(forTurn("text_delta", turnId).put("text", text));
            case AgentEvent.ThinkingDelta(String text) -> send(forTurn("thinking_delta", turnId).put("text", text));
            case AgentEvent.StreamReset(String reason) -> send(forTurn("stream_reset", turnId).put("reason", reason));
            case AgentEvent.ToolStarted started -> send(forTurn("tool_started", turnId)
                    .put("callId", started.callId()).put("tool", started.tool()).put("title", started.title())
                    .set("input", started.input()));
            case AgentEvent.ToolFinished finished -> send(forTurn("tool_finished", turnId)
                    .put("callId", finished.callId()).put("tool", finished.tool())
                    .put("status", finished.status().name().toLowerCase(Locale.ROOT))
                    .put("text", finished.text()).put("durationMs", finished.millis()));
            case AgentEvent.ModelCallFinished(var usage) -> {
                contextTokens = usage.contextTokens();
                send(usage(turnId, usage));
            }
            // It has a conversation of its own, so it does not change how full this one is.
            case AgentEvent.SubagentCallFinished(var usage) -> send(usage(turnId, usage));
            case AgentEvent.TodosChanged(var items) -> {
                ObjectNode message = forTurn("todo_update", turnId);
                var list = message.putArray("items");
                items.forEach(item -> list.addObject().put("text", item.text())
                        .put("status", item.status().name().toLowerCase(Locale.ROOT)));
                send(message);
            }
            case AgentEvent.ContextReduced reduced -> send(forTurn("context_reduced", turnId)
                    .put("reason", reduced.reason()).put("tokensBefore", reduced.tokensBefore())
                    .put("tokensAfter", reduced.tokensAfter()));
            case AgentEvent.Notice(String text) -> send(forTurn("notice", turnId).put("text", text));
            case AgentEvent.TurnFinished(var result) -> {
                running = null; // first, so that the answer to this message can already start the next turn
                send(forTurn("turn_finished", turnId)
                        .put("reason", result.end().name().toLowerCase(Locale.ROOT))
                        .put("text", result.text()).put("steps", result.steps()).put("costUsd", result.costUsd()));
            }
        }
    }

    private synchronized ObjectNode usage(String turnId, Usage usage) {
        turnCost += usage.costUsd();
        sessionCost += usage.costUsd();
        return forTurn("usage_update", turnId)
                .put("input", usage.input()).put("output", usage.output())
                .put("cacheRead", usage.cacheRead()).put("cacheWrite", usage.cacheWrite())
                .put("turnCostUsd", turnCost).put("sessionCostUsd", sessionCost)
                .put("contextTokens", contextTokens).put("contextBudget", config.context().budgetTokens());
    }

    @Override
    public Answer ask(ApprovalRequest request) throws InterruptedException {
        String id = "a" + approvalCount.incrementAndGet();
        var question = new CompletableFuture<Answer>();
        openQuestions.put(id, question);
        ObjectNode message = forTurn("approval_request", running == null ? "" : running.turnId())
                .put("approvalId", id).put("callId", request.callId()).put("tool", request.tool())
                .put("title", request.title()).put("rule", request.why());
        if (request.alwaysRule() != null) message.put("alwaysRule", request.alwaysRule().text());
        send(message.set("preview", Previews.toJson(request.preview())));
        try {
            return question.get();
        } catch (ExecutionException e) {
            return new Deny("The question failed");
        } finally {
            openQuestions.remove(id);
        }
    }

    /** Only a headline. A full record can be very large, so the Inspector asks for it when it is opened. */
    private void traced(int number, TraceEntry entry) {
        ObjectNode message = forTurn("trace_step", running == null ? "" : running.turnId()).put("stepId", number);
        switch (entry) {
            case TraceEntry.ModelCall call -> {
                message.put("kind", "model_call").put("durationMs", call.millis()).put("costUsd", call.costUsd());
                message.put("title", call.error() != null
                        ? "failed, attempt " + call.attempt()
                        : call.response().path("stop_reason").asText());
                message.put("failed", call.error() != null);
            }
            case TraceEntry.ToolCall call -> message.put("kind", "tool_call").put("durationMs", call.millis())
                    .put("title", call.tool() + (call.permission().isEmpty() ? "" : ", " + call.permission()))
                    .put("failed", call.status() != ToolStatus.OK);
            case TraceEntry.Compaction compaction -> message.put("kind", "compaction")
                    .put("durationMs", compaction.millis())
                    .put("title", "%,d to about %,d tokens".formatted(
                            compaction.tokensBefore(), compaction.tokensAfter()));
        }
        send(message);
    }

    private static ObjectNode object(String type) {
        return JSON.createObjectNode().put("type", type);
    }

    private static ObjectNode forTurn(String type, String turnId) {
        return object(type).put("turnId", turnId);
    }

    private void error(String code, String text, boolean fatal) {
        send(object("error").put("code", code).put("message", text).put("fatal", fatal));
    }

    private static String describe(Throwable e) {
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }

    private synchronized void send(JsonNode message) {
        out.print(message + "\n"); // JSON escapes line breaks inside strings, so this is always exactly one line
        out.flush();
    }
}
