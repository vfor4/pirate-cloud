package agent.llm;

import agent.loop.CancelToken;

/** The only door to the model. Tests use a scripted fake, so they need no key and cost nothing. */
public interface LlmClient {

    /**
     * One model call. Blocks until the answer is complete.
     *
     * @throws CancelledException if {@code cancel} fires first. The unfinished answer must not go into the history.
     * @throws LlmException if the call failed and retrying did not help
     */
    LlmResponse stream(LlmRequest request, StreamListener listener, CancelToken cancel);
}
