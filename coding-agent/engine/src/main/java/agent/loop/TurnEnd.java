package agent.loop;

/** Why a turn ended. */
public enum TurnEnd {
    COMPLETED,
    CANCELLED,
    MAX_STEPS,
    MAX_COST,
    REPEATED_CALL,
    OUTPUT_LIMIT,
    CONTEXT_FULL,
    REFUSED,
    ERROR
}
