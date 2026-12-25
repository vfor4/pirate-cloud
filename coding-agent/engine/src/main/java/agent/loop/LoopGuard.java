package agent.loop;

import agent.llm.Usage;
import agent.message.Block;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Optional;

/** Counts what one turn has used and says when to stop. Create a new one for each turn. */
public final class LoopGuard {

    private record Call(String tool, JsonNode input) {}

    private final LoopLimits limits;
    private int steps;
    private double costUsd;
    private List<Call> lastCalls = List.of();
    private int sameCallCount;

    public LoopGuard(LoopLimits limits) {
        this.limits = limits;
    }

    /** Ask before each model call. Empty means: go on. */
    public Optional<TurnEnd> limitReached() {
        if (steps >= limits.maxSteps()) return Optional.of(TurnEnd.MAX_STEPS);
        if (costUsd >= limits.maxCostUsd()) return Optional.of(TurnEnd.MAX_COST);
        return Optional.empty();
    }

    /** Tell the guard about each finished model call. */
    public void recordStep(Usage usage) {
        steps++;
        recordCost(usage.costUsd());
    }

    /** For model calls that are not a step of their own, such as writing a summary. */
    public void recordCost(double usd) {
        costUsd += usd;
    }

    /**
     * Ask once per step, before running its tools. True if the model is stuck asking for the same thing. Only steps
     * in a row count: running the tests again after an edit is normal work.
     */
    public boolean isRepeating(List<Block.ToolUse> calls) {
        List<Call> current = calls.stream().map(call -> new Call(call.name(), call.input())).toList();
        sameCallCount = current.equals(lastCalls) ? sameCallCount + 1 : 1;
        lastCalls = current;
        return sameCallCount >= limits.maxSameCall();
    }

    public int steps() {
        return steps;
    }

    public double costUsd() {
        return costUsd;
    }
}
