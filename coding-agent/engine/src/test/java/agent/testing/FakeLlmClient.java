package agent.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;

import agent.llm.CancelledException;
import agent.llm.LlmClient;
import agent.llm.LlmException;
import agent.llm.LlmRequest;
import agent.llm.LlmResponse;
import agent.llm.StopReason;
import agent.llm.StreamListener;
import agent.llm.Usage;
import agent.loop.CancelToken;
import agent.message.Block;
import agent.message.Msg;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/**
 * Plays scripted answers instead of calling the API. Like the real API, it rejects an invalid history. It also fails
 * if an old message was changed, which would break thinking signatures and the prompt cache.
 */
public final class FakeLlmClient implements LlmClient {

    public static final ObjectMapper JSON = new ObjectMapper();
    public static final double COST_PER_CALL = 0.01;

    private interface Step {
        LlmResponse play(StreamListener listener, CancelToken cancel);
    }

    private final Deque<Step> script = new ArrayDeque<>();
    private final List<LlmRequest> requests = new ArrayList<>();
    private StopReason lastStop;
    private boolean wasRewound;

    // ---- writing the script ----

    public FakeLlmClient says(String text) {
        return answers(StopReason.END_TURN, new Block.Text(text));
    }

    public FakeLlmClient calls(Block.ToolUse... calls) {
        return answers(StopReason.TOOL_USE, calls);
    }

    public FakeLlmClient answers(StopReason stop, Block... blocks) {
        script.add((listener, cancel) -> {
            for (Block block : blocks) if (block instanceof Block.Text text) listener.onText(text.text());
            var message = new Msg.Assistant(List.of(blocks), JSON.createArrayNode());
            return new LlmResponse(message, stop, "", new Usage(100, 10, 0, 0, COST_PER_CALL));
        });
        return this;
    }

    public FakeLlmClient fails(String message) {
        script.add((listener, cancel) -> {
            throw new LlmException(message);
        });
        return this;
    }

    /** Streams some text, loses the connection, and then succeeds. */
    public FakeLlmClient retriesThenSays(String lostText, String reason, String text) {
        says(text);
        Step success = script.removeLast();
        script.add((listener, cancel) -> {
            listener.onText(lostText);
            listener.onRetry(reason);
            return success.play(listener, cancel);
        });
        return this;
    }

    /** Streams some text and then hangs until the user cancels. {@code streaming} opens once the text was sent. */
    public FakeLlmClient hangsAfter(String text, CountDownLatch streaming) {
        script.add((listener, cancel) -> {
            listener.onText(text);
            var cancelled = new CountDownLatch(1);
            try (var ignored = cancel.onCancel(cancelled::countDown)) {
                streaming.countDown();
                cancelled.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw new CancelledException(text);
        });
        return this;
    }

    public static Block.ToolUse call(String id, String tool, Map<String, ?> input) {
        return new Block.ToolUse(id, tool, JSON.valueToTree(input));
    }

    // ---- playing it ----

    @Override
    public LlmResponse stream(LlmRequest request, StreamListener listener, CancelToken cancel) {
        HistoryRules.check(request.messages(), lastStop == StopReason.PAUSE_TURN);
        if (!requests.isEmpty() && !wasRewound) {
            List<Msg> before = requests.getLast().messages();
            List<Msg> now = request.messages();
            assertEquals(before, now.subList(0, Math.min(before.size(), now.size())), "An old message was changed");
        }
        wasRewound = false;
        requests.add(request);
        Step step = script.poll();
        if (step == null) throw new AssertionError("The loop called the model more often than the test expected");
        LlmResponse response = step.play(listener, cancel);
        lastStop = response.stop();
        return response;
    }

    /** Tell the fake that the end of the history was cut off on purpose. */
    public void rewound() {
        wasRewound = true;
    }

    public List<LlmRequest> requests() {
        return List.copyOf(requests);
    }

    public Msg lastMessageOfRequest(int index) {
        return requests.get(index).messages().getLast();
    }
}
