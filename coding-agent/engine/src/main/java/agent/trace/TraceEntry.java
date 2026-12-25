package agent.trace;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonTypeName;
import com.fasterxml.jackson.databind.JsonNode;

/** What the Inspector will show: one entry per attempt to call the model and one per tool call. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
public sealed interface TraceEntry {

    /**
     * @param request the exact request body. The API key is not in it, because it travels in a header.
     * @param response the complete answer, or null if the attempt failed
     * @param error why the attempt failed, or null
     */
    @JsonTypeName("model_call")
    record ModelCall(
            int attempt, JsonNode request, JsonNode response, String error, double costUsd, long millis)
            implements TraceEntry {}

    @JsonTypeName("tool_call")
    record ToolCall(String callId, String tool, JsonNode input, String result, boolean isError, long millis)
            implements TraceEntry {}
}
