package agent.evals;

/**
 * One run of one task. {@code passed} is the only thing that says whether the work is good. {@code end} only says how
 * the agent stopped, and an agent can happily finish with a wrong solution.
 */
public record RunResult(
        String variant, String task, int run, boolean passed, String end, int steps, double seconds, double costUsd,
        double cacheHitRate, int failedCalls, String judge) {}
