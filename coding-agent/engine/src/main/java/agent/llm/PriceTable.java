package agent.llm;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Turns tokens into dollars. Prices are per million tokens. */
public final class PriceTable {

    /** @param maxPromptTokens the price applies to prompts up to this size. Some models charge more for long ones. */
    public record Price(long maxPromptTokens, double input, double cacheWrite, double cacheRead, double output) {}

    private final Map<String, List<Price>> prices;

    public PriceTable(Map<String, List<Price>> prices) {
        this.prices = prices;
    }

    /** Fails for an unknown model. Counting it as free would silently switch off the cost limit. */
    public double cost(String model, long input, long output, long cacheRead, long cacheWrite) {
        List<Price> tiers = prices.get(model);
        if (tiers == null || tiers.isEmpty()) {
            throw new IllegalArgumentException("No price for model '" + model + "' in the config");
        }
        long prompt = input + cacheRead + cacheWrite;
        List<Price> sorted = tiers.stream().sorted(Comparator.comparingLong(Price::maxPromptTokens)).toList();
        Price price = sorted.stream()
                .filter(tier -> prompt <= tier.maxPromptTokens())
                .findFirst()
                .orElse(sorted.getLast());
        return (input * price.input() + cacheWrite * price.cacheWrite() + cacheRead * price.cacheRead()
                + output * price.output()) / 1_000_000;
    }
}
