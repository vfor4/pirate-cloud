package agent.context;

import agent.message.Msg;
import agent.permission.Mode;
import agent.permission.Workspace;
import agent.tools.ReadLog;
import agent.tools.TodoList;
import agent.tools.TodoWriteTool;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Facts that change during a session. They are not in the system prompt, because every change there would make the
 * cache and all thinking blocks invalid.
 *
 * <p>A reminder has the role "system", which the model trusts more than a user message. So <b>nothing that a file or
 * the model wrote may go in here</b>, or a file could promote itself. That is why it only counts the open tasks and
 * does not quote them.
 */
public final class Reminders {

    private static final int STALE_AFTER_ANSWERS = 10;
    private static final int MAX_FILES = 20;

    private final Workspace workspace;
    private final Supplier<Mode> mode;
    private final ReadLog readLog;
    private final TodoList todos;
    private final Clock clock;

    public Reminders(Workspace workspace, Supplier<Mode> mode, ReadLog readLog, TodoList todos, Clock clock) {
        this.workspace = workspace;
        this.mode = mode;
        this.readLog = readLog;
        this.todos = todos;
        this.clock = clock;
    }

    /** What is true now. The caller only sends it if it differs from the last one. */
    String current(List<Msg> history) {
        List<String> lines = new ArrayList<>();
        lines.add("Date: " + LocalDate.now(clock));
        lines.add(switch (mode.get()) {
            case DEFAULT -> "Mode: default. The user is asked before edits and commands.";
            case ACCEPT_EDITS -> "Mode: acceptEdits. Edits run without a question, the user is asked before commands.";
            case UNATTENDED -> "Mode: unattended. Nobody is there to answer a question or to approve something. Edits "
                    + "and commands run at once. You work on a copy of the project with a branch of its own. When you "
                    + "stop, the harness commits your changes, runs the tests, and the user reviews the result. In your "
                    + "last answer, say what you changed, why, and what is unfinished or uncertain.";
            case PLAN -> "Mode: plan. Edits and commands are refused. Explore, then answer with a plan.";
        });
        List<String> changed = readLog.changedOutside().stream().limit(MAX_FILES)
                .map(file -> "\"" + workspace.display(file).replaceAll("[\\p{Cntrl}\"]", "?") + "\"").toList();
        if (!changed.isEmpty()) {
            lines.add("Changed since you read them, by the user or by a command: " + String.join(", ", changed)
                    + ". Read them again before you rely on them.");
        }
        if (todos.openCount() > 0 && answersSinceLastUpdate(history) >= STALE_AFTER_ANSWERS) {
            lines.add("Your task list still has open tasks and you have not updated it for a while. If it is no longer "
                    + "right, update it.");
        }
        return String.join("\n", lines);
    }

    private static int answersSinceLastUpdate(List<Msg> history) {
        int answers = 0;
        for (Msg message : history.reversed()) {
            if (!(message instanceof Msg.Assistant answer)) continue;
            if (answer.toolCalls().stream().anyMatch(call -> call.name().equals(TodoWriteTool.NAME))) break;
            answers++;
        }
        return answers;
    }
}
