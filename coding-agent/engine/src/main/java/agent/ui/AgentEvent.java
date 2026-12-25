package agent.ui;

import agent.llm.Usage;
import agent.loop.TurnResult;
import com.fasterxml.jackson.databind.JsonNode;

/** What the outside world can see. The terminal and VS Code are both just listeners. */
public sealed interface AgentEvent {

    record TextDelta(String text) implements AgentEvent {}

    /** The model call failed and is tried again. Text shown since the last ModelCallFinished is void. */
    record StreamReset(String reason) implements AgentEvent {}

    record ToolStarted(String callId, String tool, JsonNode input) implements AgentEvent {}

    /** Sent for every call, even one that never started. */
    record ToolFinished(String callId, String tool, String text, boolean isError) implements AgentEvent {}

    record ModelCallFinished(Usage usage) implements AgentEvent {}

    /** Always the last event of a turn. */
    record TurnFinished(TurnResult result) implements AgentEvent {}
}
