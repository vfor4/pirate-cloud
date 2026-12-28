package agent.fake;

import static agent.fake.ApiRequest.JSON;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Sends one answer as server-sent events, in the order the real API uses. */
final class AnswerStream {

    private static final long SLOW_MILLIS = 500;

    /** Ends the answer in the middle, on purpose. */
    static final class Broken extends IOException {
        Broken() {
            super("connection dropped on purpose");
        }
    }

    private final OutputStream out;
    private final Answer answer;
    private final long pauseMillis;

    /** @param pauseMillis time between two pieces of text */
    AnswerStream(OutputStream out, Answer answer, long pauseMillis) {
        this.out = out;
        this.answer = answer;
        this.pauseMillis = answer.delivery() == Answer.Delivery.SLOW ? SLOW_MILLIS : pauseMillis;
    }

    void send(ApiRequest request, PromptCache.Tokens tokens) throws IOException, InterruptedException {
        ObjectNode start = event("message_start");
        ObjectNode message = start.putObject("message").put("id", "msg_fake_" + UUID.randomUUID().toString().substring(0, 8))
                .put("type", "message").put("role", "assistant").put("model", request.model());
        message.putArray("content");
        message.putNull("stop_reason").putNull("stop_sequence");
        ObjectNode usage = message.putObject("usage")
                .put("input_tokens", answer.pretendInput() > 0 ? answer.pretendInput() : tokens.input())
                .put("cache_creation_input_tokens", tokens.write5m() + tokens.write1h())
                .put("cache_read_input_tokens", tokens.cacheRead());
        usage.putObject("cache_creation").put("ephemeral_5m_input_tokens", tokens.write5m())
                .put("ephemeral_1h_input_tokens", tokens.write1h());
        usage.put("output_tokens", 1);
        send(start);
        send(event("ping"));

        int index = 0;
        thinking(index++, request);
        for (JsonNode block : answer.blocks()) {
            if (ApiRequest.isType(block, "text")) text(index++, block.path("text").asText());
            else toolCall(index++, block);
        }

        ObjectNode end = event("message_delta");
        ObjectNode delta = end.putObject("delta").put("stop_reason", answer.stop()).putNull("stop_sequence");
        if (answer.stopCategory() != null) {
            delta.putObject("stop_details").put("type", "refusal").put("category", answer.stopCategory())
                    .putNull("explanation");
        }
        end.putObject("usage").put("output_tokens", outputTokens());
        send(end);
        send(event("message_stop"));
    }

    long outputTokens() {
        if (answer.pretendOutput() > 0) return answer.pretendOutput();
        long chars = answer.thinking().length();
        for (JsonNode block : answer.blocks()) chars += block.toString().length();
        return Math.ceilDiv(chars, 4);
    }

    private void thinking(int index, ApiRequest request) throws IOException {
        // Without "summarized" the text stays empty, but the block and its signature still come.
        boolean visible = request.body().at("/thinking/display").asText().equals("summarized");
        String shown = visible ? answer.thinking() : "";
        start(index, JSON.createObjectNode().put("type", "thinking").put("thinking", "").put("signature", ""));
        if (visible) delta(index, "thinking_delta", "thinking", shown);
        delta(index, "signature_delta", "signature",
                Signatures.sign(request, shown, answer.stop().equals("pause_turn"), answer.signature()));
        stop(index);
    }

    private void text(int index, String text) throws IOException, InterruptedException {
        start(index, JSON.createObjectNode().put("type", "text").put("text", ""));
        String[] words = text.split("(?<= )");
        for (int i = 0; i < words.length; i++) {
            if (i == words.length / 2 && answer.delivery() == Answer.Delivery.DROPPED) throw new Broken();
            if (i == words.length / 2 && answer.delivery() == Answer.Delivery.ERROR_EVENT) {
                ObjectNode error = event("error");
                error.putObject("error").put("type", "overloaded_error").put("message", "Overloaded");
                send(error);
                throw new Broken();
            }
            delta(index, "text_delta", "text", words[i]);
            Thread.sleep(pauseMillis);
        }
        stop(index);
    }

    /** The input comes as pieces of JSON. Only all of them together can be parsed. */
    private void toolCall(int index, JsonNode call) throws IOException {
        ObjectNode empty = call.deepCopy();
        empty.putObject("input");
        start(index, empty);
        String input = call.path("input").toString();
        int middle = input.length() / 2;
        delta(index, "input_json_delta", "partial_json", input.substring(0, middle));
        if (answer.delivery() != Answer.Delivery.HALF_A_CALL) {
            delta(index, "input_json_delta", "partial_json", input.substring(middle));
        }
        stop(index);
    }

    private void start(int index, ObjectNode block) throws IOException {
        ObjectNode event = event("content_block_start").put("index", index);
        event.set("content_block", block);
        send(event);
    }

    private void delta(int index, String type, String field, String value) throws IOException {
        ObjectNode event = event("content_block_delta").put("index", index);
        event.putObject("delta").put("type", type).put(field, value);
        send(event);
    }

    private void stop(int index) throws IOException {
        send(event("content_block_stop").put("index", index));
    }

    private static ObjectNode event(String type) {
        return JSON.createObjectNode().put("type", type);
    }

    private void send(ObjectNode event) throws IOException {
        String text = "event: " + event.path("type").asText() + "\ndata: " + event + "\n\n";
        out.write(text.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }
}
