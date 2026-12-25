package agent.llm;

import agent.message.Msg;
import agent.tools.ToolSpec;
import java.util.List;

/** Everything the model gets to see. The API remembers nothing, so each request holds the whole conversation. */
public record LlmRequest(String system, List<ToolSpec> tools, List<Msg> messages) {}
