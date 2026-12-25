package agent.llm;

/** The user pressed stop while the model was writing. */
public class CancelledException extends RuntimeException {
    private final String partialText;

    public CancelledException(String partialText) {
        super("Cancelled by the user");
        this.partialText = partialText;
    }

    /** The text that was already on screen. May be empty. */
    public String partialText() {
        return partialText;
    }
}
