package agent.llm;

/** The model call failed for good. Errors that are worth retrying were already retried inside the client. */
public class LlmException extends RuntimeException {
    public LlmException(String message) {
        super(message);
    }

    public LlmException(String message, Throwable cause) {
        super(message, cause);
    }
}
