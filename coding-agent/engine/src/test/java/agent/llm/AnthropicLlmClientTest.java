package agent.llm;

import static agent.testing.FakeApi.*;
import static org.junit.jupiter.api.Assertions.*;

import agent.loop.CancelToken;
import agent.message.Block;
import agent.message.Msg;
import agent.testing.FakeApi;
import agent.tools.ToolSpec;
import agent.trace.TraceEntry;
import com.anthropic.client.okhttp.AnthropicOkHttpClientAsync;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Uses the real SDK over real HTTP, but against {@link FakeApi}. */
@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class AnthropicLlmClientTest {

    private static final PriceTable PRICES = new PriceTable(
            Map.of("claude-sonnet-5-6", List.of(new PriceTable.Price(1_000_000, 2.00, 2.50, 0.10, 10.00))));
    private static final ToolSpec READ = ToolSpec.of("Read", "Reads a file", """
            {"type":"object","required":["path"],"additionalProperties":false,
             "properties":{"path":{"type":"string","description":"File path"}}}""");

    private final FakeApi api;
    private final List<TraceEntry.ModelCall> trace = new CopyOnWriteArrayList<>();
    private final List<String> heard = new CopyOnWriteArrayList<>();
    private final CancelToken cancel = new CancelToken();
    private final StreamListener listener = new StreamListener() {
        @Override
        public void onText(String delta) {
            heard.add(delta);
        }

        @Override
        public void onRetry(String reason) {
            heard.add("RETRY");
        }
    };

    AnthropicLlmClientTest() throws Exception {
        api = new FakeApi();
    }

    @AfterEach
    void stop() {
        api.close();
    }

    private LlmClient client(Duration idleTimeout) {
        var sdk = AnthropicOkHttpClientAsync.builder().apiKey("test-key").baseUrl(api.url()).maxRetries(0).build();
        var settings = new AnthropicLlmClient.Settings(
                "claude-sonnet-5-6", "medium", 64_000, idleTimeout, Duration.ofMinutes(1));
        var retries = new RetryPolicy(3, Duration.ofMillis(10), Duration.ofMillis(50));
        return new AnthropicLlmClient(sdk, settings, PRICES, retries,
                entry -> trace.add((TraceEntry.ModelCall) entry));
    }

    private LlmResponse send(Msg... messages) {
        return client(Duration.ofSeconds(10))
                .stream(new LlmRequest("Be helpful.", List.of(READ), List.of(messages)), listener, cancel);
    }

    private LlmResponse send() {
        return send(Msg.User.text("Hi"));
    }

    // ---- the normal way ----

    @Test
    void streamsTextAndCountsTokensAndCost() {
        api.streams(answer("Hel", "lo"));
        LlmResponse response = send();
        assertEquals(List.of("Hel", "lo"), heard);
        assertEquals("Hello", response.message().text());
        assertEquals(StopReason.END_TURN, response.stop());
        // (100 * 2.00 + 2000 * 2.50 + 30000 * 0.10 + 400 * 10.00) / 1,000,000
        assertEquals(0.0122, response.usage().costUsd(), 1e-9);
        assertEquals(new Usage(100, 400, 30_000, 2_000, response.usage().costUsd()), response.usage());
    }

    @Test
    void theRequestHasTheRightShape() {
        api.streams(answer("ok"));
        send();
        JsonNode body = api.requests.getFirst();
        assertEquals("claude-sonnet-5-6", body.path("model").asText());
        assertEquals(64_000, body.path("max_tokens").asInt());
        assertTrue(body.path("stream").asBoolean());
        assertEquals("medium", body.at("/output_config/effort").asText());
        assertEquals("adaptive", body.at("/thinking/type").asText());
        assertEquals("summarized", body.at("/thinking/display").asText());
        assertEquals("Be helpful.", body.at("/system/0/text").asText());
        assertEquals("ephemeral", body.at("/system/0/cache_control/type").asText());
        assertEquals("ephemeral", body.at("/cache_control/type").asText());
        assertEquals("Read", body.at("/tools/0/name").asText());
        assertEquals(READ.inputSchema(), body.at("/tools/0/input_schema"));
        assertEquals("Hi", body.at("/messages/0/content/0/text").asText());
        assertTrue(body.path("tool_choice").isMissingNode(), "this model rejects a forced tool choice");
        assertTrue(body.path("temperature").isMissingNode(), "this model rejects sampling settings");
    }

    @Test
    void anAnswerGoesBackExactlyAsItCame() {
        api.streams(stream(START, thinking(0, "", "sig-1"), text(1, "Let me look."),
                thinking(2, "I need the file.", "sig-2"), toolUse(3, "c1", "Read", Map.of("path", "a \"b\".txt")),
                end("tool_use"), STOP));
        LlmResponse response = send();
        assertEquals(StopReason.TOOL_USE, response.stop());
        Block.ToolUse call = response.message().toolCalls().getFirst();
        assertEquals("a \"b\".txt", call.input().path("path").asText());

        api.streams(answer("done"));
        send(Msg.User.text("Hi"), response.message(),
                new Msg.User(List.of(new Block.ToolResult("c1", "content", false))), new Msg.Reminder("Be quick."));
        JsonNode content = api.requests.getLast().at("/messages/1/content");
        assertEquals(4, content.size());
        // An empty thinking block still carries a signature, so it must not disappear.
        assertEquals("", content.at("/0/thinking").asText("missing"));
        assertEquals("sig-1", content.at("/0/signature").asText());
        assertEquals("I need the file.", content.at("/2/thinking").asText());
        assertEquals("sig-2", content.at("/2/signature").asText());
        assertEquals("a \"b\".txt", content.at("/3/input/path").asText());
        assertEquals("c1", api.requests.getLast().at("/messages/2/content/0/tool_use_id").asText());
        assertEquals("system", api.requests.getLast().at("/messages/3/role").asText());
    }

    @Test
    void anUnfinishedThinkingBlockIsDropped() {
        api.streams(stream(START, text(0, "Part one."), thinking(1, "hm", ""), end("max_tokens"), STOP));
        LlmResponse response = send();
        assertEquals(StopReason.MAX_TOKENS, response.stop());
        assertEquals(List.of(new Block.Text("Part one.")), response.message().blocks());
        assertEquals(1, response.message().raw().size());
    }

    @Test
    void reportsRefusalsAndUnknownStopReasons() {
        api.streams(stream(START, """
                {"type":"message_delta","delta":{"stop_reason":"refusal","stop_sequence":null,\
                "stop_details":{"type":"refusal","category":"cyber","explanation":"no"}},\
                "usage":{"output_tokens":1}}""", STOP));
        LlmResponse refusal = send();
        assertEquals(StopReason.REFUSAL, refusal.stop());
        assertEquals("cyber", refusal.stopDetail());

        api.streams(stream(START, text(0, "x"), end("brand_new_reason"), STOP));
        LlmResponse unknown = send();
        assertEquals(StopReason.UNKNOWN, unknown.stop());
        assertEquals("brand_new_reason", unknown.stopDetail());
    }

    // ---- retries ----

    @Test
    void retriesAnOverloadedServerAndTracesEachAttempt() {
        api.fails(529, "overloaded_error", "Overloaded").streams(answer("ok"));
        assertEquals("ok", send().message().text());
        assertEquals(List.of("RETRY", "ok"), heard);
        assertEquals(2, trace.size());
        assertTrue(trace.get(0).error().contains("Overloaded"), trace.get(0).error());
        assertEquals(2, trace.get(1).attempt());
        assertEquals(api.requests.get(1).path("messages"), trace.get(1).request().path("messages"));
        assertFalse(trace.toString().contains("test-key"));
    }

    @Test
    void waitsAsLongAsTheServerSays() {
        api.fails(429, "rate_limit_error", "Slow down", "retry-after", "1").streams(answer("ok"));
        long start = System.nanoTime();
        send();
        assertTrue(System.nanoTime() - start >= 1_000_000_000L, "came back too early");
    }

    @Test
    void doesNotRetryAMistakeInTheRequest() {
        api.fails(400, "invalid_request_error", "messages: wrong");
        var error = assertThrows(LlmException.class, this::send);
        assertTrue(error.getMessage().contains("messages: wrong"), error.getMessage());
        assertEquals(1, api.requests.size());
    }

    @Test
    void doesNotRetryWhenTheServerForbidsIt() {
        api.fails(429, "rate_limit_error", "Not today", "x-should-retry", "false");
        assertThrows(LlmException.class, this::send);
        assertEquals(1, api.requests.size());
    }

    @Test
    void givesUpAfterTheLastAttempt() {
        for (int i = 0; i < 3; i++) api.fails(500, "api_error", "Broken");
        assertThrows(LlmException.class, this::send);
        assertEquals(3, api.requests.size());
    }

    @Test
    void anErrorInTheMiddleOfAnAnswerStartsAgain() {
        api.streams(stream(START, text(0, "Half"), error("overloaded_error"))).streams(answer("Whole"));
        assertEquals("Whole", send().message().text());
        assertEquals(List.of("Half", "RETRY", "Whole"), heard);
    }

    @Test
    void anAnswerThatEndsTooEarlyStartsAgain() {
        api.streams(stream(START, text(0, "Half"))).streams(answer("Whole"));
        assertEquals("Whole", send().message().text());
        assertEquals(List.of("Half", "RETRY", "Whole"), heard);
    }

    @Test
    void aSilentConnectionIsGivenUpAndRetried() {
        api.hangsAfter().streams(answer("ok"));
        var request = new LlmRequest("s", List.of(), List.of(Msg.User.text("Hi")));
        assertEquals("ok", client(Duration.ofMillis(500)).stream(request, listener, cancel).message().text());
    }

    // ---- cancel ----

    private void cancelOnceTheServerHangs(int textParts) {
        Thread.ofVirtual().start(() -> {
            try {
                api.hanging.await();
                while (heard.size() < textParts) Thread.sleep(10);
            } catch (InterruptedException ignored) {
                return;
            }
            cancel.cancel();
        });
    }

    @Test
    void cancelBeforeTheFirstByte() {
        api.hangsAfter();
        cancelOnceTheServerHangs(0);
        long start = System.nanoTime();
        assertThrows(CancelledException.class, this::send);
        assertTrue(System.nanoTime() - start < 5_000_000_000L, "cancel took too long");
        assertEquals(1, api.requests.size());
    }

    @Test
    void cancelBeforeTheFirstByteAlsoClosesTheConnection() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            var closed = CompletableFuture.supplyAsync(() -> {
                try (var connection = server.accept()) {
                    var in = connection.getInputStream();
                    in.read(new byte[100_000]);
                    cancel.cancel();
                    while (in.read(new byte[100_000]) >= 0) {} // -1 means: the client hung up
                    return true;
                } catch (IOException e) {
                    return true; // a hard reset is also fine
                }
            });
            var sdk = AnthropicOkHttpClientAsync.builder().apiKey("k").maxRetries(0)
                    .baseUrl("http://127.0.0.1:" + server.getLocalPort()).build();
            var settings = new AnthropicLlmClient.Settings(
                    "claude-sonnet-5-6", "medium", 100, Duration.ofSeconds(10), Duration.ofSeconds(10));
            var client = new AnthropicLlmClient(sdk, settings, PRICES, RetryPolicy.DEFAULT, entry -> {});
            var request = new LlmRequest("s", List.of(), List.of(Msg.User.text("Hi")));
            assertThrows(CancelledException.class, () -> client.stream(request, listener, cancel));
            assertTrue(closed.get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void cancelInTheMiddleKeepsTheTextAndClosesTheConnection() throws Exception {
        api.hangsAfter(stream(START, text(0, "The answer is")));
        cancelOnceTheServerHangs(1);
        var cancelled = assertThrows(CancelledException.class, this::send);
        assertEquals("The answer is", cancelled.partialText());
        assertTrue(api.disconnected.await(5, TimeUnit.SECONDS), "the server should not go on writing for nobody");
        assertEquals(1, trace.size());
    }

    @Test
    void cancelWhileWaitingForTheNextAttempt() {
        api.fails(429, "rate_limit_error", "Slow down", "retry-after", "60");
        Thread.ofVirtual().start(() -> {
            while (heard.isEmpty()) Thread.onSpinWait();
            cancel.cancel();
        });
        assertThrows(CancelledException.class, this::send);
        assertEquals(1, api.requests.size());
    }

    @Test
    void aModelWithoutAPriceFailsAtTheStart() {
        var sdk = AnthropicOkHttpClientAsync.builder().apiKey("test-key").build();
        var settings = new AnthropicLlmClient.Settings(
                "claude-unknown", "medium", 1, Duration.ofSeconds(1), Duration.ofSeconds(1));
        assertThrows(IllegalArgumentException.class,
                () -> new AnthropicLlmClient(sdk, settings, PRICES, RetryPolicy.DEFAULT, entry -> {}));
    }
}
