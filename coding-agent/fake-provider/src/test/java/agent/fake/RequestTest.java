package agent.fake;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** The rules, the signatures and the cache, without a server and without an agent. */
class RequestTest {

    private static final class MovableClock extends Clock {
        Instant now = Instant.EPOCH;

        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
    }

    private final MovableClock clock = new MovableClock();
    private final PromptCache cache = new PromptCache(Duration.ofMinutes(5), clock);

    /** Question, answer with a tool call, result. The answer is signed for exactly this conversation. */
    private static ObjectNode conversation() throws Exception {
        ObjectNode body = (ObjectNode) ApiRequest.JSON.readTree("""
                {"model": "claude-sonnet-5-6", "max_tokens": 100, "stream": true,
                 "cache_control": {"type": "ephemeral"},
                 "system": [{"type": "text", "text": "%s", "cache_control": {"type": "ephemeral"}}],
                 "tools": [{"name": "A", "input_schema": {}}, {"name": "B", "input_schema": {}}],
                 "messages": [{"role": "user", "content": "Hi"}]}""".formatted("Be nice. ".repeat(400)));
        String signature = Signatures.sign(ApiRequest.of(body), "hm", false, Signatures.Kind.GOOD);
        messages(body).add(ApiRequest.JSON.readTree("""
                {"role": "assistant", "content": [{"type": "thinking", "thinking": "hm", "signature": "%s"},
                 {"type": "tool_use", "id": "t1", "name": "A", "input": {}}]}""".formatted(signature)));
        messages(body).add(ApiRequest.JSON.readTree("""
                {"role": "user", "content": [{"type": "tool_result", "tool_use_id": "t1", "content": "ok"}]}"""));
        return body;
    }

    private static ArrayNode messages(ObjectNode body) {
        return (ArrayNode) body.path("messages");
    }

    private static ObjectNode at(ObjectNode body, String path) {
        return (ObjectNode) body.at(path);
    }

    private static void check(ObjectNode body) {
        ApiRequest request = ApiRequest.of(body);
        RequestRules.check(request, Signatures.endsWithPause(request));
        Signatures.check(request);
    }

    private static void rejects(String expected, Consumer<ObjectNode> change) throws Exception {
        ObjectNode body = conversation();
        change.accept(body);
        ApiError error = assertThrows(ApiError.class, () -> check(body));
        assertTrue(error.getMessage().contains(expected), error.getMessage());
    }

    @Test
    void anUnchangedConversationIsValid() throws Exception {
        assertDoesNotThrow(() -> check(conversation()));
    }

    @Test
    void anyChangeBeforeAThinkingBlockBreaksItsSignature() throws Exception {
        rejects("starting at `messages.0`", body -> at(body, "/messages/0").put("content", "Ho"));
        rejects("starting at `system`", body -> at(body, "/system/0").put("text", "Be rude."));
        rejects("starting at `tools`", body -> ((ArrayNode) body.path("tools")).remove(1));
        rejects("starting at `messages.1`", body -> messages(body).insertObject(1).put("role", "user").put("content", "x"));
    }

    @Test
    void aChangedThinkingBlockIsInvalid() throws Exception {
        rejects("messages.1.content.0: Invalid `signature`", body -> at(body, "/messages/1/content/0").put("thinking", "ha"));
        rejects("messages.1.content.0: Invalid `signature`", body -> at(body, "/messages/1/content/0").put("signature", "x"));
    }

    @Test
    void theseChangesAreAllowed() throws Exception {
        ObjectNode body = conversation();
        at(body, "/system/0").remove("cache_control");
        body.put("max_tokens", 5);
        ArrayNode tools = (ArrayNode) body.path("tools");
        tools.add(tools.remove(0));
        assertDoesNotThrow(() -> check(body));

        ObjectNode withoutThinking = conversation();
        ((ArrayNode) withoutThinking.at("/messages/1/content")).remove(0);
        assertDoesNotThrow(() -> check(withoutThinking));

        ObjectNode otherModel = conversation().put("model", "claude-opus-5-6");
        assertDoesNotThrow(() -> check(otherModel), "a block of another model is ignored");
    }

    @Test
    void callsAndResultsBelongTogether() throws Exception {
        rejects("without `tool_result` blocks", body -> messages(body).remove(2));
        rejects("unexpected `tool_use_id`", body -> ((ArrayNode) body.at("/messages/2/content"))
                .addObject().put("type", "tool_result").put("tool_use_id", "t2").put("content", "?"));
        rejects("prefill", body -> {
            messages(body).remove(2);
            ((ArrayNode) body.at("/messages/1/content")).remove(1);
            ((ArrayNode) body.at("/messages/1/content")).addObject().put("type", "text").put("text", "a");
        });
        rejects("must be the last one", body -> {
            messages(body).addObject().put("role", "system").put("content", "x");
            messages(body).addObject().put("role", "user").put("content", "y");
        });
    }

    @Test
    void oldSettingsAreRejected() throws Exception {
        rejects("max_tokens: Field required", body -> body.remove("max_tokens"));
        rejects("temperature", body -> body.put("temperature", 0.5));
        rejects("adaptive", body -> body.putObject("thinking").put("type", "enabled"));
    }

    // ---- cache ----

    private PromptCache.Tokens send(ObjectNode body) {
        PromptCache.Plan plan = cache.plan(ApiRequest.of(body), "key");
        cache.store(plan);
        return plan.tokens();
    }

    @Test
    void theNextRequestReadsWhatTheLastOneStored() throws Exception {
        PromptCache.Tokens first = send(conversation());
        assertEquals(0, first.cacheRead());
        assertEquals(first.total(), first.write5m());

        ObjectNode longer = conversation();
        messages(longer).addObject().put("role", "user").put("content", "And now?");
        PromptCache.Tokens second = send(longer);
        assertTrue(second.cacheRead() > 900, second.toString());
        assertTrue(second.write5m() > 0 && second.write5m() < 100, second.toString());
    }

    @Test
    void aChangeOnlyLosesWhatComesAfterIt() throws Exception {
        long all = send(conversation()).total();
        ObjectNode otherQuestion = conversation();
        at(otherQuestion, "/messages/0").put("content", "Ho");
        long read = send(otherQuestion).cacheRead();
        assertTrue(read > 0 && read < all, "only tools and system prompt: " + read);

        ObjectNode otherTools = conversation();
        at(otherTools, "/tools/0").put("description", "new");
        assertEquals(0, send(otherTools).cacheRead());
        assertEquals(0, send(conversation().put("model", "claude-opus-5-6")).cacheRead());
    }

    @Test
    void anEntryLivesFiveMinutesAfterItsLastUse() throws Exception {
        send(conversation());
        clock.now = clock.now.plusSeconds(290);
        assertTrue(send(conversation()).cacheRead() > 0);
        clock.now = clock.now.plusSeconds(290);
        assertTrue(send(conversation()).cacheRead() > 0, "the second request started the time again");
        clock.now = clock.now.plusSeconds(301);
        assertEquals(0, send(conversation()).cacheRead());
    }

    @Test
    void shortPromptsAreNotStored() throws Exception {
        ObjectNode body = conversation();
        at(body, "/system/0").put("text", "Short.");
        send(body);
        PromptCache.Tokens again = send(body);
        assertEquals(again.total(), again.input());
    }

    @Test
    void atMostFourMarks() throws Exception {
        ObjectNode body = conversation();
        ArrayNode system = (ArrayNode) body.path("system");
        for (int i = 0; i < 3; i++) system.add(system.get(0).deepCopy());
        assertThrows(ApiError.class, () -> send(body), "four marks and the automatic one");
    }
}
