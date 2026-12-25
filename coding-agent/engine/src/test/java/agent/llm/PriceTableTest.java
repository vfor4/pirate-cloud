package agent.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import agent.config.Config;
import org.junit.jupiter.api.Test;

class PriceTableTest {

    @Test
    void longPromptsUseTheHigherPriceAndCachedTokensCountTowardsTheLength() throws Exception {
        var prices = new PriceTable(Config.load(null).prices());
        assertEquals(0.01, prices.cost("claude-haiku-5-5", 100_000, 0, 0, 0), 1e-9);
        // 1 token more than 100,000, most of them read from the cache: 1 * 0.50 + 100,000 * 0.05, per million
        assertEquals(0.0050005, prices.cost("claude-haiku-5-5", 1, 0, 100_000, 0), 1e-9);
    }
}
