package agent.tools;

/** What a tool returns. An error text should tell the model how to fix the problem. */
public record ToolOutcome(String text, boolean isError) {
    public static ToolOutcome ok(String text) {
        return new ToolOutcome(text, false);
    }

    public static ToolOutcome error(String text) {
        return new ToolOutcome(text, true);
    }
}
