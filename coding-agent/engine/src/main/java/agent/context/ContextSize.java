package agent.context;

import agent.llm.LlmRequest;
import agent.message.Block;
import agent.message.MessageJson;
import agent.message.Msg;
import java.util.List;

/**
 * How many tokens a conversation needs. The API tells us the exact size with each answer, so only what was added
 * after the last answer has to be guessed.
 */
public final class ContextSize {

    /** Code has more tokens per character than normal text. Rather compact a little too early than too late. */
    private static final int CHARS_PER_TOKEN = 3;

    private ContextSize() {}

    /** The size of a whole request, with the system prompt and the tools. */
    public static long of(LlmRequest request) {
        long tools = request.tools().stream().mapToLong(tool -> estimate(tool.toString())).sum();
        return of(request.messages(), estimate(request.system()) + tools);
    }

    /** @param fixed tokens of the system prompt and the tools, for a conversation without an answer yet */
    static long of(List<Msg> messages, long fixed) {
        long guessed = 0;
        for (Msg message : messages.reversed()) {
            if (message instanceof Msg.Assistant answer && answer.contextTokens() > 0) {
                return answer.contextTokens() + guessed;
            }
            guessed += estimate(message);
        }
        return fixed + guessed;
    }

    static long estimate(Msg message) {
        return switch (message) {
            case Msg.User user -> user.blocks().stream().mapToLong(ContextSize::estimate).sum();
            case Msg.Reminder reminder -> estimate(reminder.text());
            case Msg.Assistant assistant -> estimate(assistant.raw().toString());
        };
    }

    static long estimate(Block block) {
        return switch (block) {
            case Block.Text text -> estimate(text.text());
            case Block.ToolResult result -> estimate(result.text());
            case Block.Thinking thinking -> estimate(thinking.summary());
            case Block.ToolUse use -> estimate(use.input().toString());
            case Block.Other other -> 0;
        };
    }

    static long estimate(String text) {
        return Math.ceilDiv(text.length(), CHARS_PER_TOKEN);
    }
}
