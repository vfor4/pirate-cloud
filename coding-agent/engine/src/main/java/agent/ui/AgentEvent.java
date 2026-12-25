package agent.ui;

import agent.llm.Usage;
import agent.loop.TurnResult;
import agent.tools.TodoList;
import agent.tools.ToolStatus;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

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

    /** A model call of a subagent. Its text is not shown, but it costs money. */
    record SubagentCallFinished(Usage usage) implements AgentEvent {}

    record TodosChanged(List<TodoList.Item> items) implements AgentEvent {}

    /** The conversation was replaced by a summary. The number of tokens after it is an estimate. */
    record ContextReduced(String reason, long tokensBefore, long tokensAfter) implements AgentEvent {}

    /** Something the user should know, but that does not stop the work. */
    record Notice(String text) implements AgentEvent {}

    /** Always the last event of a turn. */
    record TurnFinished(TurnResult result) implements AgentEvent {}
}
