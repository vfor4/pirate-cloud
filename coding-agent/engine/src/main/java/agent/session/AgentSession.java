package agent.session;

import agent.loop.AgentLoop;
import agent.loop.CancelToken;
import agent.loop.TurnResult;
import agent.message.History;
import agent.message.Msg;
import agent.permission.Mode;
import agent.permission.PermissionGate;
import agent.tools.ReadLog;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** One conversation and everything that belongs to it. The terminal and later VS Code talk to this class. */
public final class AgentSession {

    /** @param historySize how long the history was before this turn */
    private record Turn(String text, int historySize) {}

    private final String id;
    private final AgentLoop loop;
    private final PermissionGate permissions;
    private final Checkpoints checkpoints;
    private final ReadLog readLog;
    private final UserMessageBuilder messageBuilder;
    private final History history = new History();
    private final List<Turn> turns = new ArrayList<>();

    public AgentSession(
            String id, AgentLoop loop, PermissionGate permissions, Checkpoints checkpoints, ReadLog readLog,
            UserMessageBuilder messageBuilder) {
        this.id = id;
        this.loop = loop;
        this.permissions = permissions;
        this.checkpoints = checkpoints;
        this.readLog = readLog;
        this.messageBuilder = messageBuilder;
    }

    public String id() {
        return id;
    }

    /** Starts the conversation again from nothing. The files stay as they are. */
    public void clear() {
        history.cutTo(0);
        turns.clear();
        checkpoints.clear();
        readLog.clear();
    }

    public TurnResult runTurn(String text, CancelToken cancel) {
        return runTurn(text, null, cancel);
    }

    /** @param editor what is open in VS Code, or null */
    public TurnResult runTurn(String text, EditorContext editor, CancelToken cancel) {
        turns.add(new Turn(text, history.messages().size()));
        checkpoints.beginTurn();
        return loop.runTurn(history, new Msg.User(messageBuilder.build(text, editor)), cancel);
    }

    /** What the user asked so far. The first one is number 1 for {@link #rewind}. */
    public List<String> requests() {
        return turns.stream().map(Turn::text).toList();
    }

    /** Goes back to the moment before a request: both the conversation and the files. */
    public Checkpoints.Restored rewind(int number) throws IOException {
        if (number < 1 || number > turns.size()) {
            throw new IllegalArgumentException("There is no request number " + number + ".");
        }
        Checkpoints.Restored result = checkpoints.restore(number - 1);
        history.cutTo(turns.get(number - 1).historySize());
        turns.subList(number - 1, turns.size()).clear();
        readLog.clear();
        return result;
    }

    public Mode mode() {
        return permissions.mode();
    }

    public void setMode(Mode mode) {
        permissions.setMode(mode);
    }
}
