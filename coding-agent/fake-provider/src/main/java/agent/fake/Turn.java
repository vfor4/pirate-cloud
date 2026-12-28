package agent.fake;

import agent.fake.ApiRequest.Message;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/**
 * Where the conversation stands. Everything here is read from the request, like a real model does it. That is why a
 * scenario still works after a restart of the server or of the agent.
 *
 * @param text what the user typed last
 * @param step how many answers the model already gave to it. 0 for the first one.
 * @param compacted whether the harness replaced the old conversation by a summary during this turn
 * @param wantsSummary whether the harness asks for that summary now
 * @param attempt 1, or higher if exactly this request failed before
 */
record Turn(
        String text, int step, List<JsonNode> results, boolean compacted, boolean wantsSummary, int attempt,
        PromptCache.Tokens tokens) {

    /** Texts of the harness of this project. Its own notes in user messages all start with a bracket. */
    private static final String HARNESS_NOTE = "[";
    private static final String SUMMARY_REQUEST = "This conversation is getting too long. Write a summary now.";
    private static final String SUMMARY_START = "[The conversation so far was long, so it was replaced by this summary";

    static Turn of(ApiRequest request, int attempt, PromptCache.Tokens tokens) {
        List<Message> messages = request.messages();
        Message last = messages.reversed().stream().filter(message -> message.role().equals("user")).findFirst()
                .orElseThrow();
        boolean wantsSummary = last.blocks("text").stream()
                .anyMatch(block -> block.path("text").asText().contains(SUMMARY_REQUEST));

        int step = 0;
        for (Message message : messages.reversed()) {
            if (message.role().equals("assistant")) step++;
            if (!message.role().equals("user")) continue;
            List<String> texts = message.blocks("text").stream().map(block -> block.path("text").asText()).toList();
            for (String text : texts.reversed()) {
                if (text.startsWith(HARNESS_NOTE)) continue;
                boolean compacted = texts.stream().anyMatch(other -> other.startsWith(SUMMARY_START));
                return new Turn(text, step, last.blocks("tool_result"), compacted, wantsSummary, attempt, tokens);
            }
        }
        return new Turn("", step, last.blocks("tool_result"), false, wantsSummary, attempt, tokens);
    }

    /** The result of one call of the last step. Empty if there is none. */
    String result(int index) {
        return index < results.size() ? ApiRequest.textOf(results.get(index)) : "";
    }

    boolean failed(int index) {
        return index >= results.size() || results.get(index).path("is_error").asBoolean();
    }

    /** The start of a result, to show in an answer that the model really saw it. */
    String quote(int index) {
        String line = result(index).strip().lines().findFirst().orElse("(empty)").strip();
        return (failed(index) ? "error: " : "") + (line.length() <= 150 ? line : line.substring(0, 150) + "...");
    }
}
