package agent.session;

import agent.context.Compactor;
import agent.context.ContextBuilder;
import agent.context.ContextReport;
import agent.llm.Usage;
import agent.loop.AgentLoop;
import agent.loop.CancelToken;
import agent.loop.TurnResult;
import agent.mcp.McpConnections;
import agent.message.Block;
import agent.message.History;
import agent.message.MessageJson;
import agent.message.Msg;
import agent.permission.Mode;
import agent.permission.PermissionGate;
import agent.tools.ReadLog;
import agent.tools.TodoList;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * One conversation and everything that belongs to it. The terminal and VS Code talk to this class.
 *
 * <p>Every change is also written to the transcript. {@link #open} plays an old transcript again through the same
 * methods that wrote it, so there is no second version of the rules that could differ.
 */
public final class AgentSession implements AutoCloseable {

    /** The parts a session is made of. */
    public record Parts(
            AgentLoop loop, Compactor compactor, ContextBuilder context, Compactor.Settings contextSettings,
            PermissionGate permissions, Checkpoints checkpoints, ReadLog readLog, TodoList todos,
            UserMessageBuilder messageBuilder, Transcript transcript, McpConnections mcp) {}

    /** One request, how everything was before it, and what the model said during it. */
    private record Turn(
            String text, List<Msg> messagesBefore, List<TodoList.Item> todosBefore, List<String> answers) {}

    /** One line of the conversation as a person sees it. */
    public record Line(boolean fromUser, String text) {}

    private final String id;
    private final Parts parts;
    private final Transcript transcript;
    private final Totals totals = new Totals();
    private final List<Turn> turns = new ArrayList<>();
    private final History history = new History(new History.Listener() {
        @Override
        public void appended(Msg message) {
            transcript().write(new SessionEvent.Appended(MessageJson.toJson(message)));
            if (message instanceof Msg.Assistant answer && !answer.text().isBlank() && !turns().isEmpty()) {
                turns().getLast().answers().add(answer.text());
            }
        }

        @Override
        public void restarted(Msg.User start) {
            parts().readLog().clear(); // the model no longer sees what it read
            transcript().write(new SessionEvent.Compacted(MessageJson.toJson(start)));
        }
    });

    private Transcript transcript() {
        return transcript;
    }

    private Parts parts() {
        return parts;
    }

    private List<Turn> turns() {
        return turns;
    }

    public AgentSession(String id, Parts parts) {
        this.id = id;
        this.parts = parts;
        this.transcript = parts.transcript();
    }

    // ---- start and resume ----

    /** Call this once before anything else. Loads the old conversation, if there is one. */
    public void open(String workspace, String fingerprint) throws IOException {
        List<SessionEvent> events = transcript.read();
        var player = new Object() {
            String lastFingerprint = fingerprint;
        };
        transcript.withoutWriting(() -> {
            for (SessionEvent event : events) {
                if (event instanceof SessionEvent.Opened opened) {
                    if (!opened.fingerprint().equals(player.lastFingerprint)) dropThinking();
                    player.lastFingerprint = opened.fingerprint();
                } else {
                    replay(event);
                }
            }
        });
        if (!player.lastFingerprint.equals(fingerprint)) dropThinking();
        transcript.write(new SessionEvent.Opened(Instant.now().toString(), workspace, fingerprint));
        answerOpenCalls();
    }

    private void replay(SessionEvent event) {
        switch (event) {
            case SessionEvent.Opened opened -> throw new IllegalStateException("handled by the caller");
            case SessionEvent.TurnStarted(String text) -> beginTurn(text);
            case SessionEvent.Appended(JsonNode message) -> history.append(MessageJson.fromJson(message));
            case SessionEvent.Compacted(JsonNode start) -> history.restart((Msg.User) MessageJson.fromJson(start));
            case SessionEvent.Rewound(int number) -> {
                parts.checkpoints().forgetFrom(number - 1);
                forgetFrom(number);
            }
            case SessionEvent.Cleared cleared -> clear();
            case SessionEvent.Used(Usage usage) -> totals.add(usage);
            case SessionEvent.TodosChanged(var items) -> parts.todos().set(items);
            case SessionEvent.CopySaved copy -> parts.checkpoints().replay(copy);
            case SessionEvent.FileWritten written -> parts.checkpoints().replay(written);
        }
    }

    /**
     * Thinking blocks are signed against the system prompt and the tools. If those changed, for example after an
     * update of this program, the API would reject the old blocks. Without them the conversation is still complete.
     */
    private void dropThinking() {
        history.resetTo(withoutThinking(history.messages()));
        turns.replaceAll(turn -> new Turn(turn.text(), withoutThinking(turn.messagesBefore()), turn.todosBefore(),
                turn.answers()));
    }

    private static List<Msg> withoutThinking(List<Msg> messages) {
        return messages.stream().map(message -> {
            if (!(message instanceof Msg.Assistant answer)) return message;
            ArrayNode raw = answer.raw().deepCopy();
            for (int i = raw.size() - 1; i >= 0; i--) if (raw.get(i).path("type").asText().contains("thinking")) raw.remove(i);
            return Msg.Assistant.of(raw, answer.contextTokens());
        }).toList();
    }

    /** If the program ended while tools were running, their calls have no result, and the API would refuse that. */
    private void answerOpenCalls() {
        List<Msg> messages = history.messages();
        if (messages.isEmpty() || !(messages.getLast() instanceof Msg.Assistant answer)) return;
        if (answer.toolCalls().isEmpty()) return;
        history.append(new Msg.User(answer.toolCalls().stream().<Block>map(call -> new Block.ToolResult(call.id(),
                "Interrupted: the program ended while this ran. It may or may not have had an effect. Check before "
                        + "you do it again.", true)).toList()));
    }

    // ---- turns ----

    public TurnResult runTurn(String text, CancelToken cancel) {
        return runTurn(text, null, cancel);
    }

    /** @param editor what is open in VS Code, or null */
    public TurnResult runTurn(String text, EditorContext editor, CancelToken cancel) {
        beginTurn(text);
        var request = new Msg.User(parts.messageBuilder().build(text, editor, history.messages()));
        return parts.loop().runTurn(history, request, cancel);
    }

    private void beginTurn(String text) {
        transcript.write(new SessionEvent.TurnStarted(text));
        turns.add(new Turn(text, history.messages(), parts.todos().items(), new ArrayList<>()));
        parts.checkpoints().beginTurn();
    }

    /** Called for every model call, also for summaries. */
    public void count(Usage usage) {
        totals.add(usage);
        transcript.write(new SessionEvent.Used(usage));
    }

    // ---- commands ----

    /** What the user asked so far. The first one is number 1 for {@link #rewind}. */
    public List<String> requests() {
        return turns.stream().map(Turn::text).toList();
    }

    /** Goes back to the moment before a request: both the conversation and the files. */
    public Checkpoints.Restored rewind(int number) throws IOException {
        if (number < 1 || number > turns.size()) {
            throw new IllegalArgumentException("There is no request number " + number + ".");
        }
        Checkpoints.Restored result = parts.checkpoints().restore(number - 1);
        transcript.write(new SessionEvent.Rewound(number));
        transcript.withoutWriting(() -> forgetFrom(number));
        return result;
    }

    private void forgetFrom(int number) {
        Turn turn = turns.get(number - 1);
        history.resetTo(turn.messagesBefore());
        parts.todos().set(turn.todosBefore());
        parts.readLog().clear();
        turns.subList(number - 1, turns.size()).clear();
    }

    /** Starts the conversation again from nothing. The files stay as they are. */
    public void clear() {
        transcript.write(new SessionEvent.Cleared());
        transcript.withoutWriting(() -> {
            history.resetTo(List.of());
            turns.clear();
            parts.checkpoints().clear();
            parts.readLog().clear();
            parts.todos().set(List.of());
        });
    }

    /** Replaces the conversation by a summary now, without waiting until it is too long. */
    public String compact(CancelToken cancel) {
        if (history.messages().size() < 2) return "There is nothing to summarize yet.";
        long before = parts.context().size(history.messages());
        var outcome = parts.compactor().compact(history, null, "you asked for it", cancel);
        if (!outcome.done()) return "The conversation could not be summarized. It is unchanged.";
        return "Summarized: %,d to about %,d tokens, for $%.4f.".formatted(
                before, parts.context().size(history.messages()), outcome.costUsd());
    }

    public String contextReport() {
        return ContextReport.of(parts.context(), parts.contextSettings(), history.messages());
    }

    public String costReport() {
        return totals.report();
    }

    // ---- state ----

    public String id() {
        return id;
    }

    public double costUsd() {
        return totals.costUsd();
    }

    /** The conversation as a person sees it, also after a summary. */
    public List<Line> lines() {
        List<Line> lines = new ArrayList<>();
        for (Turn turn : turns) {
            lines.add(new Line(true, turn.text()));
            turn.answers().forEach(answer -> lines.add(new Line(false, answer)));
        }
        return lines;
    }

    public List<TodoList.Item> todos() {
        return parts.todos().items();
    }

    public Mode mode() {
        return parts.permissions().mode();
    }

    public void setMode(Mode mode) {
        parts.permissions().setMode(mode);
    }

    @Override
    public void close() throws IOException {
        parts.mcp().close();
        transcript.close();
    }
}
