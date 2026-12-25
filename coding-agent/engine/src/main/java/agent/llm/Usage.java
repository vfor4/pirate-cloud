package agent.llm;

/** Tokens and price of one model call. {@code input} counts only the tokens that did not come from the cache. */
public record Usage(long input, long output, long cacheRead, long cacheWrite, double costUsd) {

    /** The size of the whole conversation after this call: everything that went in and what came out. */
    public long contextTokens() {
        return input + cacheRead + cacheWrite + output;
    }
}
