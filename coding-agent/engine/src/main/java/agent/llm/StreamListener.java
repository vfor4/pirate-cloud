package agent.llm;

/** Receives the answer piece by piece while the model writes it. Always called on the thread that called the client. */
public interface StreamListener {
    void onText(String delta);

    /** The attempt failed and starts again from the beginning. Text received so far is void. */
    void onRetry(String reason);
}
