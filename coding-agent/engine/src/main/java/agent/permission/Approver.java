package agent.permission;

/** Asks the user. The terminal and later VS Code implement it. */
public interface Approver {

    sealed interface Answer {}

    record AllowOnce() implements Answer {}

    /** Allow it now and store {@link ApprovalRequest#alwaysRule}. */
    record AllowAlways() implements Answer {}

    /** @param reason goes to the model. May be empty. */
    record Deny(String reason) implements Answer {}

    /** Waits for the answer. A cancel interrupts the waiting thread. */
    Answer ask(ApprovalRequest request) throws InterruptedException;

    /** For one-shot mode. Nobody is there, and no answer is a no. */
    Approver NOBODY = request -> new Deny("Nobody is here to approve it. In one-shot mode, only calls that a rule "
            + "or the mode allows can run");
}
