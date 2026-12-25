package agent.llm;

import agent.message.Msg;
import agent.tools.ToolSpec;
import java.util.List;

/**
 * Everything the model gets to see. The API remembers nothing, so each request holds the whole conversation.
 *
 * @param maxOutputTokens how long the answer may get, or 0 for the value from the settings
 */
public record LlmRequest(String system, List<ToolSpec> tools, List<Msg> messages, long maxOutputTokens) {

    public LlmRequest(String system, List<ToolSpec> tools, List<Msg> messages) {
        this(system, tools, messages, 0);
    }
}
