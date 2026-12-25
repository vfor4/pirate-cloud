package agent.tools;

import agent.loop.CancelToken;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;

/**
 * Lets the model write down its plan. The tool does nothing to the project. It helps because the model reads its own
 * list again and again, and because you can see what it is up to.
 */
public final class TodoWriteTool implements Tool {

    public static final String NAME = "TodoWrite";

    private static final ToolSpec SPEC = ToolSpec.of(NAME, """
            Writes your task list. It replaces the old list, so always send all tasks.

            Use it when a request needs three or more separate steps, or names several things to do. Do not use it \
            for a question or a small change.

            How to use it: write the list before you start. Set a task to in_progress when you begin it, and to done \
            as soon as it is really finished, before you go on. Only one task can be in_progress. If tests fail or \
            something is missing, the task is not done. Add tasks you discover on the way. The user sees the list.""",
            """
            {"type": "object", "required": ["items"], "additionalProperties": false, "properties": {
              "items": {"type": "array", "description": "The complete list, in the order you will work", "items": {
                "type": "object", "required": ["text", "status"], "additionalProperties": false, "properties": {
                  "text": {"type": "string", "description": "What to do, in a few words"},
                  "status": {"type": "string", "enum": ["pending", "in_progress", "done"]}}}}}}""");

    private final TodoList list;

    public TodoWriteTool(TodoList list) {
        this.list = list;
    }

    @Override
    public ToolSpec spec() {
        return SPEC;
    }

    /** READ, because it changes nothing outside this program. So nobody has to approve it. */
    @Override
    public Access access() {
        return Access.READ;
    }

    @Override
    public Proposal propose(JsonNode input) {
        return Proposal.reading("", parse(input).size() + " tasks");
    }

    @Override
    public ToolOutcome run(JsonNode input, CancelToken cancel) {
        list.set(parse(input));
        return ToolOutcome.ok("Saved. " + list.openCount() + " of " + list.items().size() + " tasks are open.");
    }

    private static List<TodoList.Item> parse(JsonNode input) {
        List<TodoList.Item> items = new ArrayList<>();
        for (JsonNode item : input.get("items")) {
            String text = item.path("text").asText("").strip();
            if (text.isEmpty()) throw new IllegalArgumentException("Every item needs a text.");
            items.add(new TodoList.Item(text, switch (item.path("status").asText()) {
                case "pending" -> TodoList.Status.PENDING;
                case "in_progress" -> TodoList.Status.IN_PROGRESS;
                case "done" -> TodoList.Status.DONE;
                default -> throw new IllegalArgumentException(
                        "The status of '" + text + "' must be pending, in_progress or done.");
            }));
        }
        long active = items.stream().filter(item -> item.status() == TodoList.Status.IN_PROGRESS).count();
        if (active > 1) {
            throw new IllegalArgumentException("Only one task can be in_progress, but " + active + " are. Work on one "
                    + "task at a time.");
        }
        return items;
    }
}
