package agent.fake;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** The body of a request to /v1/messages, in a form that is easy to walk through. */
record ApiRequest(JsonNode body, String model, List<JsonNode> tools, List<JsonNode> system, List<Message> messages) {

    static final ObjectMapper JSON = new ObjectMapper();

    record Message(String role, List<JsonNode> content) {
        List<JsonNode> blocks(String type) {
            return content.stream().filter(block -> isType(block, type)).toList();
        }
    }

    static ApiRequest of(JsonNode body) {
        List<Message> messages = new ArrayList<>();
        for (JsonNode message : body.path("messages")) {
            messages.add(new Message(message.path("role").asText(), blocks(message.path("content"))));
        }
        return new ApiRequest(body, body.path("model").asText(), list(body.path("tools")),
                blocks(body.path("system")), messages);
    }

    /** The API takes a plain string as a short form of one text block. */
    private static List<JsonNode> blocks(JsonNode content) {
        if (!content.isTextual()) return list(content);
        return List.of(JSON.createObjectNode().put("type", "text").put("text", content.asText()));
    }

    private static List<JsonNode> list(JsonNode array) {
        List<JsonNode> result = new ArrayList<>();
        array.forEach(result::add);
        return result;
    }

    static boolean isType(JsonNode block, String type) {
        return block.path("type").asText().equals(type);
    }

    static boolean isThinking(JsonNode block) {
        return isType(block, "thinking");
    }

    /** Text of a tool result, which can be a string or a list of blocks. */
    static String textOf(JsonNode toolResult) {
        var text = new StringBuilder();
        for (JsonNode block : blocks(toolResult.path("content"))) text.append(block.path("text").asText());
        return text.toString();
    }

    /** The block without its cache mark. The mark says how to store the text and is not a part of it. */
    static String plain(JsonNode block) {
        if (!block.has("cache_control")) return block.toString();
        ObjectNode copy = block.deepCopy();
        copy.remove("cache_control");
        return copy.toString();
    }

    static ArrayNode array(List<String> texts) {
        ArrayNode array = JSON.createArrayNode();
        texts.forEach(array::add);
        return array;
    }

    /** Short, because a collision does no harm here. */
    static String hash(String text) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has it
        }
    }
}
