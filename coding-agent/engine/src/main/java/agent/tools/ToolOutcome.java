package agent.tools;

/**
 * What a tool returns. An error text should tell the model how to fix the problem.
 *
 * @param costUsd what the call itself cost, if it used a model. It counts towards the limit of the turn.
 */
public record ToolOutcome(String text, boolean isError, double costUsd) {
    public static ToolOutcome ok(String text) {
        return new ToolOutcome(text, false, 0);
    }

    public static ToolOutcome error(String text) {
        return new ToolOutcome(text, true, 0);
    }
}
