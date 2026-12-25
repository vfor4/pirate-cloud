package agent.tools;

/** What a tool can do to the world. Decides whether it may run in parallel and whether it needs permission. */
public enum Access {
    READ,
    EDIT,
    EXECUTE
}
