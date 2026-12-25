package agent.message;

import com.fasterxml.jackson.databind.JsonNode;

/** One piece of a message. A single assistant message can hold thinking, text and several tool calls. */
public sealed interface Block {

    record Text(String text) implements Block {}

    record Thinking(String summary) implements Block {}

    /** The model asks for a tool. Nothing has happened yet: the harness decides what to do with it. */
    record ToolUse(String id, String name, JsonNode input) implements Block {}

    /** The harness answers a {@link ToolUse}. Both share the same id. */
    record ToolResult(String toolUseId, String text, boolean isError) implements Block {}

    /** A block type this version does not know. Kept so that it is not lost silently. */
    record Other(String type) implements Block {}
}
