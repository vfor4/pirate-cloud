package agent.llm;

/** The call was not made, because it could have cost more than is left. */
public final class BudgetReachedException extends LlmException {
    public BudgetReachedException(String message) {
        super(message);
    }
}
