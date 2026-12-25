package agent.message;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;

/** Messages as JSON, in the same form the API uses. For the transcript. */
public final class MessageJson {

    private static final ObjectMapper JSON = new ObjectMapper();

    private MessageJson() {}

    public static ObjectNode toJson(Msg message) {
        ObjectNode json = JSON.createObjectNode();
        switch (message) {
            case Msg.User user -> {
                ArrayNode content = json.put("role", "user").putArray("content");
                user.blocks().forEach(block -> content.add(toJson(block)));
            }
            case Msg.Reminder reminder -> json.put("role", "system").put("content", reminder.text());
            case Msg.Assistant assistant -> json.put("role", "assistant")
                    .put("contextTokens", assistant.contextTokens()).set("content", assistant.raw());
        }
        return json;
    }

    private static JsonNode toJson(Block block) {
        ObjectNode json = JSON.createObjectNode();
        return switch (block) {
            case Block.Text text -> json.put("type", "text").put("text", text.text());
            case Block.ToolResult result -> json.put("type", "tool_result").put("tool_use_id", result.toolUseId())
                    .put("content", result.text()).put("is_error", result.isError());
            // Only the model writes these, and its messages are stored as they came.
            case Block.Thinking b -> throw new IllegalArgumentException("Not in a user message: " + b);
            case Block.ToolUse b -> throw new IllegalArgumentException("Not in a user message: " + b);
            case Block.Other b -> throw new IllegalArgumentException("Not in a user message: " + b);
        };
    }

    public static Msg fromJson(JsonNode json) {
        JsonNode content = json.path("content");
        return switch (json.path("role").asText()) {
            case "user" -> new Msg.User(blocks(content));
            case "system" -> new Msg.Reminder(content.asText());
            case "assistant" -> Msg.Assistant.of(content, json.path("contextTokens").asLong());
            default -> throw new IllegalArgumentException("Unknown role in " + json);
        };
    }

    static List<Block> blocks(JsonNode content) {
        List<Block> blocks = new ArrayList<>();
        for (JsonNode block : content) {
            String type = block.path("type").asText("unknown");
            blocks.add(switch (type) {
                case "text" -> new Block.Text(block.path("text").asText());
                case "thinking" -> new Block.Thinking(block.path("thinking").asText());
                case "tool_use" -> new Block.ToolUse(
                        block.path("id").asText(), block.path("name").asText(), block.path("input"));
                case "tool_result" -> new Block.ToolResult(block.path("tool_use_id").asText(),
                        block.path("content").asText(), block.path("is_error").asBoolean());
                default -> new Block.Other(type);
            });
        }
        return blocks;
    }
}
