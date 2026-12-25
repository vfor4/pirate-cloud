package agent.trace;

import agent.tools.ToolStatus;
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

    /**
     * @param permission what was decided, for example "allowed once by the user". Empty if it never came to that.
     * @param why the rule or mode behind the decision
     * @param millis without the time the user needed to answer
     */
    @JsonTypeName("tool_call")
    record ToolCall(
            String callId, String tool, JsonNode input, String permission, String why, ToolStatus status,
            String result, long millis)
            implements TraceEntry {}

    /**
     * The conversation was replaced by a summary.
     *
     * @param start the message the conversation goes on with
     * @param tokensAfter an estimate, the exact number comes with the next model call
     */
    @JsonTypeName("compaction")
    record Compaction(String reason, long tokensBefore, long tokensAfter, JsonNode start, long millis)
            implements TraceEntry {}
}
