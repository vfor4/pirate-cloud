package agent.background;

import agent.context.ContextSize;
import agent.llm.BudgetReachedException;
import agent.llm.LlmClient;
import agent.llm.LlmRequest;
import agent.llm.LlmResponse;
import agent.llm.PriceTable;
import java.util.function.DoubleConsumer;

/**
 * The money of one task. All its model calls go through here, also those for subagents and summaries.
 *
 * <p>In a chat, the limit is checked after each call, and you are there to see it. Here nobody is. So before each call
 * we work out the most it could cost. An answer gets only as many tokens as the rest of the money can pay for, and if
 * that is too little for a useful answer, there is no call.
 */
final class Budget {

    /** Below this, an answer would probably be cut off in the middle. */
    static final long SHORTEST_ANSWER = 2_000;

    /** The size of the prompt is partly a guess, so we add a bit. */
    private static final double SAFETY = 1.1;

    private final double limitUsd;
    private final DoubleConsumer onSpent;
    private double spent;
    private double reserved;

    /**
     * @param spent what the task has already used, for example before a restart
     * @param onSpent hears the cost of each call
     */
    Budget(double limitUsd, double spent, DoubleConsumer onSpent) {
        this.limitUsd = limitUsd;
        this.spent = spent;
        this.onSpent = onSpent;
    }

    LlmClient guard(LlmClient client, String model, PriceTable prices, long maxOutputTokens) {
        return (request, listener, cancel) -> {
            long prompt = (long) (ContextSize.of(request) * SAFETY);
            // As if nothing came from the cache: after a long test run, it may be gone.
            double promptUsd = prices.cost(model, 0, 0, 0, prompt);
            double usdPerToken = (prices.cost(model, 0, 1_000_000, 0, prompt) - promptUsd) / 1_000_000;
            double most;
            long answer;
            synchronized (this) {
                double left = limitUsd - spent - reserved - promptUsd;
                answer = Math.min(maxOutputTokens, (long) (left / usdPerToken));
                if (answer < SHORTEST_ANSWER) {
                    throw new BudgetReachedException("Stopped before the cost limit of $" + limitUsd + ": $"
                            + Math.round(spent * 10_000) / 10_000.0 + " is spent, and the next model call could go over it.");
                }
                most = promptUsd + answer * usdPerToken;
                reserved += most;
            }
            try {
                LlmResponse response = client.stream(
                        new LlmRequest(request.system(), request.tools(), request.messages(), answer), listener, cancel);
                synchronized (this) {
                    spent += response.usage().costUsd();
                }
                onSpent.accept(response.usage().costUsd());
                return response;
            } finally {
                synchronized (this) {
                    reserved -= most;
                }
            }
        };
    }

    synchronized double spent() {
        return spent;
    }
}
