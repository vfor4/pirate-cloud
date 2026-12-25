package agent.background;

import static org.junit.jupiter.api.Assertions.*;

import agent.config.Config;
import agent.llm.BudgetReachedException;
import agent.llm.LlmClient;
import agent.llm.LlmRequest;
import agent.llm.PriceTable;
import agent.llm.StreamListener;
import agent.loop.CancelToken;
import agent.message.Msg;
import agent.testing.FakeLlmClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BudgetTest {

    private static final String MODEL = "claude-sonnet-5-6"; // 2.50 to write the prompt, 10 for the answer

    private static LlmClient guard(Budget budget, LlmClient model) throws Exception {
        return budget.guard(model, MODEL, new PriceTable(Config.load(null).prices()), 64_000);
    }

    private static LlmRequest request(int characters) {
        return new LlmRequest("x".repeat(characters), List.of(), List.of(Msg.User.text("hi")), 0);
    }

    @Test
    void anAnswerGetsWhatTheRestCanPay() throws Exception {
        var model = new FakeLlmClient().says("a").says("b");
        guard(new Budget(10, 0, usd -> {}), model).stream(request(10), StreamListener.NONE, new CancelToken());
        assertEquals(64_000, model.requests().get(0).maxOutputTokens());
        guard(new Budget(1, 0.9, usd -> {}), model).stream(request(10), StreamListener.NONE, new CancelToken());
        long answer = model.requests().get(1).maxOutputTokens();
        assertTrue(answer > 9_000 && answer <= 10_000, "0.10 pays for almost 10,000 tokens, not " + answer);
    }

    @Test
    void aLongPromptCanBeTooExpensiveBeforeAnyAnswer() throws Exception {
        var model = new FakeLlmClient().says("a");
        var client = guard(new Budget(0.10, 0, usd -> {}), model); // 200,000 characters: about 50,000 tokens, 0.13
        assertThrows(BudgetReachedException.class, () -> client.stream(request(200_000), StreamListener.NONE, new CancelToken()));
        assertTrue(model.requests().isEmpty());
    }

    /** A subagent and the main agent, or two subagents, share the money. */
    @Test
    void twoCallsAtOnceCannotPromiseTheSameMoney() throws Exception {
        var inside = new CountDownLatch(1);
        var goOn = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var model = new FakeLlmClient().says("a");
        var client = guard(new Budget(0.10, 0, usd -> {}), (request, listener, cancel) -> {
            calls.incrementAndGet();
            inside.countDown();
            try {
                goOn.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return model.stream(request, listener, cancel);
        });
        Thread first = Thread.ofVirtual().start(() -> client.stream(request(10), StreamListener.NONE, new CancelToken()));
        inside.await();
        assertThrows(BudgetReachedException.class, () -> client.stream(request(10), StreamListener.NONE, new CancelToken()));
        goOn.countDown();
        first.join();
        assertEquals(1, calls.get());
    }

    @Test
    void theLedgerKnowsTheDayAndTheTaskAfterARestart(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("a/spending.txt");
        Clock monday = Clock.fixed(Instant.parse("2026-12-21T10:00:00Z"), ZoneOffset.UTC);
        new Ledger(file, monday).add("one", 0.25);
        new Ledger(file, monday).add("two", 0.5);
        var tuesday = new Ledger(file, Clock.offset(monday, Duration.ofDays(1)));
        tuesday.add("one", 1);
        assertEquals(1, tuesday.today(), 1e-9);
        assertEquals(1.25, tuesday.ofTask("one"), 1e-9);
        assertEquals(0.75, new Ledger(file, monday).today(), 1e-9);
        assertEquals(3, Files.readAllLines(file).size());
    }
}
