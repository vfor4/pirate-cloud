package agent.testing;

import static org.junit.jupiter.api.Assertions.fail;

import agent.message.Block;
import agent.message.Msg;
import java.util.List;

/** The rules the real API enforces with a 400 error. Checking them here makes such bugs fail in free tests. */
public final class HistoryRules {

    private HistoryRules() {}

    public static void check(List<Msg> messages, boolean mayEndWithAssistant) {
        if (messages.isEmpty() || !(messages.getFirst() instanceof Msg.User)) {
            fail("The conversation must start with a user message");
        }
        for (int i = 0; i < messages.size(); i++) {
            Msg previous = i == 0 ? null : messages.get(i - 1);
            Msg next = i + 1 == messages.size() ? null : messages.get(i + 1);
            switch (messages.get(i)) {
                case Msg.User user -> checkUser(i, user, previous);
                case Msg.Assistant assistant -> checkAssistant(i, assistant, next, mayEndWithAssistant);
                case Msg.Reminder reminder -> {
                    if (!(previous instanceof Msg.User)) fail(at(i) + "a reminder must follow a user message");
                    if (next != null && !(next instanceof Msg.Assistant)) {
                        fail(at(i) + "only an assistant message may follow a reminder");
                    }
                }
            }
        }
    }

    private static void checkUser(int i, Msg.User user, Msg previous) {
        if (user.blocks().isEmpty()) fail(at(i) + "empty message");
        List<String> results = user.blocks().stream()
                .filter(Block.ToolResult.class::isInstance)
                .map(block -> ((Block.ToolResult) block).toolUseId())
                .toList();
        List<String> calls = previous instanceof Msg.Assistant assistant
                ? assistant.toolCalls().stream().map(Block.ToolUse::id).toList()
                : List.of();
        if (!results.equals(calls)) {
            fail(at(i) + "tool results " + results + " do not match the calls before them " + calls);
        }
        for (int b = 0; b < results.size(); b++) {
            if (!(user.blocks().get(b) instanceof Block.ToolResult)) {
                fail(at(i) + "tool results must come before any text");
            }
        }
    }

    private static void checkAssistant(int i, Msg.Assistant assistant, Msg next, boolean mayBeLast) {
        if (assistant.blocks().isEmpty()) fail(at(i) + "empty message");
        if (next == null && !mayBeLast) fail(at(i) + "a request must not end with an assistant message");
        if (!assistant.toolCalls().isEmpty() && !(next instanceof Msg.User)) {
            fail(at(i) + "tool calls without results");
        }
    }

    private static String at(int index) {
        return "Invalid history at messages[" + index + "]: ";
    }
}
