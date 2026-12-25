package agent.message;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.stream.Collectors;

/** One message in the conversation. */
public sealed interface Msg {

    /** What the user typed, or the results of tool calls. The API uses the same role for both. */
    record User(List<Block> blocks) implements Msg {
        public User {
            blocks = List.copyOf(blocks);
        }

        public static User text(String text) {
            return new User(List.of(new Block.Text(text)));
        }
    }

    /** A note from the harness, sent with role "system". File content cannot fake this role. */
    record Reminder(String text) implements Msg {}

    /**
     * What the model answered. {@code blocks} is for us to read. {@code raw} is the exact JSON from the API and is
     * what we send back: thinking blocks are signed, so they must return unchanged.
     *
     * @param contextTokens size of the conversation up to and including this answer, measured by the API
     */
    record Assistant(List<Block> blocks, JsonNode raw, long contextTokens) implements Msg {
        public Assistant {
            blocks = List.copyOf(blocks);
        }

        public static Assistant of(JsonNode raw, long contextTokens) {
            return new Assistant(MessageJson.blocks(raw), raw, contextTokens);
        }

        public List<Block.ToolUse> toolCalls() {
            return blocks.stream()
                    .filter(Block.ToolUse.class::isInstance)
                    .map(Block.ToolUse.class::cast)
                    .toList();
        }

        public String text() {
            return blocks.stream()
                    .filter(Block.Text.class::isInstance)
                    .map(block -> ((Block.Text) block).text())
                    .collect(Collectors.joining("\n"));
        }
    }
}
