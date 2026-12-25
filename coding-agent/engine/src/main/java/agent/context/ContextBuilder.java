package agent.context;

import agent.llm.LlmRequest;
import agent.message.History;

/** Turns the conversation into one request: tools, system prompt, history. */
public interface ContextBuilder {
    LlmRequest build(History history);
}
