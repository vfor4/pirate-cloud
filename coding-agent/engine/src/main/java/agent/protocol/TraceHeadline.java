package agent.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** One line per step for the Inspector. A full record can be very large, so it asks for that when you open it. */
final class TraceHeadline {

    private static final ObjectMapper JSON = new ObjectMapper();

    private TraceHeadline() {}

    /** @param record an entry as it is in the trace file */
    static ObjectNode of(int number, JsonNode record) {
        String kind = record.path("type").asText();
        ObjectNode message = JSON.createObjectNode().put("type", "trace_step").put("stepId", number).put("kind", kind)
                .put("durationMs", record.path("millis").asLong());
        switch (kind) {
            case "model_call" -> {
                boolean failed = record.hasNonNull("error");
                message.put("costUsd", record.path("costUsd").asDouble()).put("failed", failed).put("title", failed
                        ? "failed, attempt " + record.path("attempt").asInt()
                        : record.path("response").path("stop_reason").asText());
            }
            case "tool_call" -> {
                String permission = record.path("permission").asText();
                message.put("title", record.path("tool").asText() + (permission.isEmpty() ? "" : ", " + permission))
                        .put("failed", !record.path("status").asText().equals("OK"));
            }
            default -> message.put("title", "%,d to about %,d tokens".formatted(
                    record.path("tokensBefore").asLong(), record.path("tokensAfter").asLong()));
        }
        return message;
    }
}
