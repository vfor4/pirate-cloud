package agent.llm;

/** Why the model stopped writing. The loop must have an answer for every value. */
public enum StopReason {
    END_TURN,
    STOP_SEQUENCE,
    TOOL_USE,
    MAX_TOKENS,
    MODEL_CONTEXT_WINDOW_EXCEEDED,
    PAUSE_TURN,
    REFUSAL,
    SCHEMA_ENFORCEMENT_FAILED,
    /** A value the API added after this code was written. */
    UNKNOWN
}
