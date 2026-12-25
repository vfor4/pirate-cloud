package agent.loop;

/**
 * Protection against an agent that never finishes.
 *
 * @param maxSteps model calls per turn. One step is one model call plus the tools it asked for.
 * @param maxCostUsd price per turn. Checked between steps, so the last step can go slightly over it.
 * @param maxSameCall how many steps in a row may ask for exactly the same tool calls
 */
public record LoopLimits(int maxSteps, double maxCostUsd, int maxSameCall) {
    public static final LoopLimits DEFAULT = new LoopLimits(50, 2.00, 3);
}
