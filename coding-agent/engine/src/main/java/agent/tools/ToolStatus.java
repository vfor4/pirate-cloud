package agent.tools;

/** How a call ended. For the model, everything except OK is an error. */
public enum ToolStatus {
    OK,
    ERROR,
    DENIED,
    CANCELLED
}
