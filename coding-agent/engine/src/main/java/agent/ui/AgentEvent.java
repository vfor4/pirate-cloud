package agent.ui;

import agent.llm.Usage;
import agent.loop.TurnResult;
import agent.tools.ToolStatus;
import com.fasterxml.jackson.databind.JsonNode;

/** What the outside world can see. The terminal and VS Code are both just listeners. */
public sealed interface AgentEvent {

    record TextDelta(String text) implements AgentEvent {}

    /** A piece of the thinking summary. Short notes between tool calls also arrive here. */
    record ThinkingDelta(String text) implements AgentEvent {}

    /** The model call failed and is tried again. Text shown since the last ModelCallFinished is void. */
    record StreamReset(String reason) implements AgentEvent {}

    /** Sent after permission was given. {@code title} is one line for people. */
    record ToolStarted(String callId, String tool, String title, JsonNode input) implements AgentEvent {}

    /** Sent for every call, even one that never started. */
    record ToolFinished(String callId, String tool, ToolStatus status, String text, long millis) implements AgentEvent {}

    record ModelCallFinished(Usage usage) implements AgentEvent {}

    /** Always the last event of a turn. */
    record TurnFinished(TurnResult result) implements AgentEvent {}
}
