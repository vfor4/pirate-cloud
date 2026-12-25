package agent.context;

import agent.llm.LlmRequest;
import agent.message.History;
import agent.message.Msg;
import agent.tools.ToolSpec;
import java.util.List;

/**
 * Turns the conversation into one request. The order is fixed: tools, system prompt, history. What changes rarely
 * comes first, because the cache only helps for an unchanged start.
 */
public final class ContextBuilder {

    private final String system;
    private final List<ToolSpec> tools;
    private final Reminders reminders;

    /** @param reminders null for none */
    public ContextBuilder(String system, List<ToolSpec> tools, Reminders reminders) {
        this.system = system;
        this.tools = List.copyOf(tools);
        this.reminders = reminders;
    }

    /** The next request. Adds a reminder to the history if something changed since the last one. */
    public LlmRequest build(History history) {
        List<Msg> messages = history.messages();
        // The API only allows a system message directly after a user message.
        if (reminders != null && messages.getLast() instanceof Msg.User) {
            String text = reminders.current(messages);
            // Old reminders stay where they are. Removing one would change what later answers are signed against.
            if (!text.equals(lastReminder(messages))) history.append(new Msg.Reminder(text));
        }
        return request(history.messages());
    }

    LlmRequest request(List<Msg> messages) {
        return new LlmRequest(system, tools, messages);
    }

    public long size(List<Msg> messages) {
        long fixed = ContextSize.estimate(system)
                + tools.stream().mapToLong(tool -> ContextSize.estimate(tool.toString())).sum();
        return ContextSize.of(messages, fixed);
    }

    private static String lastReminder(List<Msg> messages) {
        for (Msg message : messages.reversed()) if (message instanceof Msg.Reminder(String text)) return text;
        return "";
    }

    String system() {
        return system;
    }

    List<ToolSpec> tools() {
        return tools;
    }
}
