package agent.fake;

import agent.fake.ApiRequest.Message;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The rules for a valid request. The real API answers a broken one with a 400, so the fake one must do that too.
 * Otherwise a bug in the harness would only show up once you pay for it.
 */
final class RequestRules {

    private RequestRules() {}

    /** @param paused whether the last answer in the request was stopped with pause_turn */
    static void check(ApiRequest request, boolean paused) {
        checkSettings(request);
        List<Message> messages = request.messages();
        if (messages.isEmpty()) throw ApiError.invalid("messages: at least one message is required");
        if (!messages.getFirst().role().equals("user")) {
            throw ApiError.invalid("messages.0: the first message must use the `user` role");
        }
        for (int i = 0; i < messages.size(); i++) {
            Message message = messages.get(i);
            Message previous = i == 0 ? null : messages.get(i - 1);
            Message next = i + 1 == messages.size() ? null : messages.get(i + 1);
            String at = "messages." + i;
            if (message.content().isEmpty()) throw ApiError.invalid(at + ": content must not be empty");
            for (JsonNode text : message.blocks("text")) {
                if (text.path("text").asText().isEmpty()) {
                    throw ApiError.invalid(at + ": text content blocks must be non-empty");
                }
            }
            switch (message.role()) {
                case "user" -> checkResults(at, message, previous);
                case "assistant" -> checkCalls(at, message, next);
                case "system" -> checkSystem(at, previous, next);
                default -> throw ApiError.invalid(at + ".role: Input should be 'user', 'assistant' or 'system'");
            }
        }
        if (messages.getLast().role().equals("assistant") && !paused) {
            throw ApiError.invalid("This model does not support assistant message prefill. The conversation must end "
                    + "with a user message.");
        }
    }

    private static void checkSettings(ApiRequest request) {
        JsonNode body = request.body();
        for (String field : List.of("model", "max_tokens", "messages")) {
            if (!body.has(field)) throw ApiError.invalid(field + ": Field required");
        }
        if (!request.model().startsWith("claude-")) {
            throw new ApiError(404, "not_found_error", "model: " + request.model());
        }
        if (!body.path("stream").asBoolean()) {
            throw ApiError.invalid("The fake provider can only stream. Send \"stream\": true.");
        }
        for (String field : List.of("temperature", "top_p", "top_k")) {
            if (body.has(field)) throw ApiError.invalid(field + ": not supported for this model");
        }
        String thinking = body.at("/thinking/type").asText("adaptive");
        if (!thinking.equals("adaptive")) {
            throw ApiError.invalid("thinking.type: \"" + thinking + "\" is not supported here. Use \"adaptive\".");
        }
        String choice = body.at("/tool_choice/type").asText("auto");
        if (choice.equals("any") || choice.equals("tool")) {
            throw ApiError.invalid("tool_choice: type \"tool\" and \"any\" are not supported for this model.");
        }
        Set<String> names = new HashSet<>();
        for (JsonNode tool : request.tools()) {
            if (!names.add(tool.path("name").asText())) throw ApiError.invalid("tools: Tool names must be unique.");
        }
    }

    /** Every result belongs to a call in the message before it, and results come first. */
    private static void checkResults(String at, Message message, Message previous) {
        Set<String> calls = previous == null ? Set.of() : ids(previous.blocks("tool_use"), "id");
        boolean otherSeen = false;
        for (int b = 0; b < message.content().size(); b++) {
            JsonNode block = message.content().get(b);
            if (!ApiRequest.isType(block, "tool_result")) {
                otherSeen = true;
                continue;
            }
            String id = block.path("tool_use_id").asText();
            if (!calls.contains(id)) {
                throw ApiError.invalid(at + ".content." + b + ": unexpected `tool_use_id` found in `tool_result` "
                        + "blocks: " + id + ". Each `tool_result` block must have a corresponding `tool_use` block in "
                        + "the previous message.");
            }
            if (otherSeen) throw ApiError.invalid(at + ": `tool_result` blocks must come before any other content");
        }
        if (ids(message.blocks("tool_result"), "tool_use_id").size() != message.blocks("tool_result").size()) {
            throw ApiError.invalid(at + ": each `tool_use` must have a single result");
        }
    }

    private static void checkCalls(String at, Message message, Message next) {
        Set<String> open = ids(message.blocks("tool_use"), "id");
        if (next != null) open.removeAll(ids(next.blocks("tool_result"), "tool_use_id"));
        if (!open.isEmpty()) {
            throw ApiError.invalid(at + ": `tool_use` ids were found without `tool_result` blocks immediately after: "
                    + String.join(", ", open) + ". Each `tool_use` block must have a corresponding `tool_result` block "
                    + "in the next message.");
        }
    }

    private static void checkSystem(String at, Message previous, Message next) {
        if (!previous.role().equals("user")) {
            throw ApiError.invalid(at + ": a `system` message must follow a `user` message");
        }
        if (next != null && !next.role().equals("assistant")) {
            throw ApiError.invalid(at + ": a `system` message must be the last one or be followed by an `assistant` "
                    + "message");
        }
    }

    private static Set<String> ids(List<JsonNode> blocks, String field) {
        Set<String> ids = new HashSet<>();
        for (JsonNode block : blocks) ids.add(block.path(field).asText());
        return ids;
    }
}
