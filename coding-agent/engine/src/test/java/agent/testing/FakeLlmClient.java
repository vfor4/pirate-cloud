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
import agent.message.MessageJson;
import agent.message.Msg;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/**
 * Plays scripted answers instead of calling the API. Like the real API, it rejects an invalid history. Each answer
 * starts with a signed thinking block, and as with the real one, the signature only fits as long as everything before
 * it stays exactly the same.
 */
public final class FakeLlmClient implements LlmClient {

    public static final ObjectMapper JSON = new ObjectMapper();
    public static final double COST_PER_CALL = 0.01;

    private interface Step {
        LlmResponse play(StreamListener listener, CancelToken cancel);
    }

    private final Deque<Step> script = new ArrayDeque<>();
    private final List<LlmRequest> requests = new ArrayList<>();
    private final Map<String, LlmRequest> signed = new HashMap<>();
    private StopReason lastStop;
    private Brain brain;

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
            LlmRequest request = requests.getLast();
            String signature = "signature-" + requests.size();
            signed.put(signature, request);
            long input = tokens(request.messages());
            long cached = requests.subList(0, requests.size() - 1).stream()
                    .mapToLong(old -> tokens(commonStart(old.messages(), request.messages()))).max().orElse(0);
            var usage = new Usage(input - cached, 10, cached, 0, COST_PER_CALL);
            var message = Msg.Assistant.of(toRaw(signature, blocks), usage.contextTokens());
            return new LlmResponse(message, stop, "", usage);
        });
        return this;
    }

    /** A model without a script. It decides only from what is in the request, like the real one. */
    public interface Brain {
        Block next(LlmRequest request);
    }

    /** Used for every call the script does not cover. */
    public void behaves(Brain brain) {
        this.brain = brain;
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

    private static JsonNode toRaw(String signature, Block... blocks) {
        ArrayNode raw = JSON.createArrayNode();
        raw.addObject().put("type", "thinking").put("thinking", "").put("signature", signature);
        for (Block block : blocks) {
            switch (block) {
                case Block.Text text -> raw.addObject().put("type", "text").put("text", text.text());
                case Block.ToolUse use -> raw.addObject().put("type", "tool_use").put("id", use.id())
                        .put("name", use.name()).set("input", use.input());
                default -> {}
            }
        }
        return raw;
    }

    /** About four characters per token, like normal text. */
    private static long tokens(List<Msg> messages) {
        return messages.stream().mapToLong(message -> MessageJson.toJson(message).toString().length()).sum() / 4;
    }

    private static List<Msg> commonStart(List<Msg> a, List<Msg> b) {
        int same = 0;
        while (same < Math.min(a.size(), b.size()) && a.get(same).equals(b.get(same))) same++;
        return a.subList(0, same);
    }

    private void checkSignatures(LlmRequest request) {
        List<Msg> messages = request.messages();
        for (int i = 0; i < messages.size(); i++) {
            if (!(messages.get(i) instanceof Msg.Assistant answer)) continue;
            LlmRequest original = signed.get(answer.raw().path(0).path("signature").asText());
            if (original == null) continue; // from another fake, for example before a restart
            assertEquals(original.messages(), messages.subList(0, i), "A message before a signed answer was changed");
            assertEquals(original.system(), request.system(), "The system prompt was changed");
            assertEquals(original.tools(), request.tools(), "The tools were changed");
        }
    }

    // ---- playing it ----

    @Override
    public LlmResponse stream(LlmRequest request, StreamListener listener, CancelToken cancel) {
        HistoryRules.check(request.messages(), lastStop == StopReason.PAUSE_TURN);
        checkSignatures(request);
        requests.add(request);
        if (script.isEmpty() && brain != null) {
            Block next = brain.next(request);
            answers(next instanceof Block.ToolUse ? StopReason.TOOL_USE : StopReason.END_TURN, next);
        }
        Step step = script.poll();
        if (step == null) throw new AssertionError("The loop called the model more often than the test expected");
        LlmResponse response = step.play(listener, cancel);
        lastStop = response.stop();
        return response;
    }

    public List<LlmRequest> requests() {
        return List.copyOf(requests);
    }

    /** Without a reminder that the harness may have added at the end. */
    public Msg lastMessageOfRequest(int index) {
        return requests.get(index).messages().reversed().stream()
                .filter(message -> !(message instanceof Msg.Reminder)).findFirst().orElseThrow();
    }
}
