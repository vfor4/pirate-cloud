package agent.fake;

import static agent.fake.ApiRequest.JSON;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What the fake model answers. Every answer starts with a thinking block, as with the real models.
 *
 * @param blocks text and tool calls
 * @param stop the stop_reason
 * @param stopCategory only for a refusal, otherwise null
 * @param pretendInput report this many input tokens instead of the counted ones, 0 for the truth
 * @param pretendOutput the same for output tokens
 */
record Answer(
        String thinking, List<JsonNode> blocks, String stop, String stopCategory, Delivery delivery,
        Signatures.Kind signature, long pretendInput, long pretendOutput) {

    /** How the answer travels. */
    enum Delivery {
        NORMAL,
        /** One word at a time, slow enough to press stop. */
        SLOW,
        /** The connection breaks in the middle. */
        DROPPED,
        /** An error event arrives in the middle. The HTTP status was already 200 then. */
        ERROR_EVENT,
        /** The connection is open, but nothing ever comes. */
        SILENT,
        /** The input of the last tool call stops in the middle, as it does at the output limit. */
        HALF_A_CALL
    }

    static Answer says(String text) {
        return new Answer("I know what to say.", List.of(text(text)), "end_turn", null, Delivery.NORMAL,
                Signatures.Kind.GOOD, 0, 0);
    }

    static Answer calls(JsonNode... calls) {
        return new Answer("I need " + (calls.length == 1 ? "a tool" : calls.length + " tools") + " for this.",
                Arrays.asList(calls), "tool_use", null, Delivery.NORMAL, Signatures.Kind.GOOD, 0, 0);
    }

    static JsonNode call(String tool, Map<String, ?> input) {
        return call(tool, JSON.<JsonNode>valueToTree(input));
    }

    static JsonNode call(String tool, JsonNode input) {
        String id = "toolu_fake_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        ObjectNode call = JSON.createObjectNode().put("type", "tool_use").put("id", id).put("name", tool);
        call.set("input", input);
        return call;
    }

    private static JsonNode text(String text) {
        return JSON.createObjectNode().put("type", "text").put("text", text);
    }

    Answer saying(String text) {
        List<JsonNode> more = new ArrayList<>(List.of(text(text)));
        more.addAll(blocks);
        return new Answer(thinking, more, stop, stopCategory, delivery, signature, pretendInput, pretendOutput);
    }

    Answer withoutContent() {
        return new Answer(thinking, List.of(), stop, stopCategory, delivery, signature, pretendInput, pretendOutput);
    }

    Answer stop(String reason) {
        return stop(reason, null);
    }

    Answer stop(String reason, String category) {
        return new Answer(thinking, blocks, reason, category, delivery, signature, pretendInput, pretendOutput);
    }

    Answer delivered(Delivery how) {
        return new Answer(thinking, blocks, stop, stopCategory, how, signature, pretendInput, pretendOutput);
    }

    Answer signed(Signatures.Kind kind) {
        return new Answer(thinking, blocks, stop, stopCategory, delivery, kind, pretendInput, pretendOutput);
    }

    Answer pretending(long input, long output) {
        return new Answer(thinking, blocks, stop, stopCategory, delivery, signature, input, output);
    }
}
