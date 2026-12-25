package agent.llm;

/** Tokens and price of one model call. {@code input} counts only the tokens that did not come from the cache. */
public record Usage(long input, long output, long cacheRead, long cacheWrite, double costUsd) {}
