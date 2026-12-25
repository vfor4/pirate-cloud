package agent.session;

import agent.loop.AgentLoop;
import agent.loop.CancelToken;
import agent.loop.TurnResult;
import agent.message.History;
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

    private final AgentLoop loop;
    private final PermissionGate permissions;
    private final Checkpoints checkpoints;
    private final ReadLog readLog;
    private final History history = new History();
    private final List<Turn> turns = new ArrayList<>();

    public AgentSession(AgentLoop loop, PermissionGate permissions, Checkpoints checkpoints, ReadLog readLog) {
        this.loop = loop;
        this.permissions = permissions;
        this.checkpoints = checkpoints;
        this.readLog = readLog;
    }

    public TurnResult runTurn(String text, CancelToken cancel) {
        turns.add(new Turn(text, history.messages().size()));
        checkpoints.beginTurn();
        return loop.runTurn(history, text, cancel);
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
