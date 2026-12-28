package agent.fake;

import static agent.fake.ApiRequest.JSON;
import static agent.fake.ApiRequest.hash;

import agent.fake.ApiRequest.Message;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Signs thinking blocks and checks them when they come back.
 *
 * <p>A signature remembers what stood before the block: a hash of the system prompt, of the tools and of each message.
 * If one of them differs later, somebody changed the history. The server itself stores nothing, so an old session is
 * still valid after a restart of the server.
 *
 * <p>How the real signature looks inside is not public. Only the behaviour is the same.
 */
final class Signatures {

    /** What a scenario can do to the signature of its answer. */
    enum Kind { GOOD, DAMAGED, OTHER_CONVERSATION }

    private static final String INVALID = "Invalid `signature` in `thinking` block";

    /** Not a real secret. It is fixed so that signatures survive a restart. */
    private static final byte[] KEY = "fake-provider".getBytes(StandardCharsets.UTF_8);

    private Signatures() {}

    static String sign(ApiRequest request, String thinking, boolean paused, Kind kind) {
        ObjectNode seen = JSON.createObjectNode();
        seen.put("model", request.model());
        seen.put("system", systemHash(request));
        seen.put("tools", toolsHash(request));
        List<String> messages = new ArrayList<>(request.messages().stream().map(Signatures::messageHash).toList());
        if (kind == Kind.OTHER_CONVERSATION) messages.set(0, hash("something else"));
        seen.set("messages", ApiRequest.array(messages));
        seen.put("previous", previousThinking(request, request.messages().size()));
        seen.put("paused", paused);
        String payload = Base64.getEncoder().encodeToString(seen.toString().getBytes(StandardCharsets.UTF_8));
        String signature = payload + "." + mac(payload, thinking);
        return kind == Kind.DAMAGED ? signature + "x" : signature;
    }

    /** Checks every thinking block of the request. */
    static void check(ApiRequest request) {
        for (int i = 0; i < request.messages().size(); i++) {
            Message message = request.messages().get(i);
            if (!message.role().equals("assistant")) continue;
            for (int b = 0; b < message.content().size(); b++) {
                JsonNode block = message.content().get(b);
                if (ApiRequest.isThinking(block)) check(request, i, "messages." + i + ".content." + b, block);
            }
        }
    }

    private static void check(ApiRequest request, int index, String at, JsonNode block) {
        JsonNode seen = open(block);
        if (seen == null) throw ApiError.invalid(at + ": " + INVALID);
        // The real API ignores a block that this model cannot read. It is not an error.
        if (!seen.path("model").asText().equals(request.model())) return;

        String change = null;
        if (!seen.path("system").asText().equals(systemHash(request))) change = "`system`";
        else if (!seen.path("tools").asText().equals(toolsHash(request))) change = "`tools`";
        JsonNode before = seen.path("messages");
        for (int m = 0; change == null && m < Math.max(before.size(), index); m++) {
            boolean same = m < before.size() && m < index
                    && before.get(m).asText().equals(messageHash(request.messages().get(m)));
            if (!same) change = "`messages." + m + "`";
        }
        String previous = previousThinking(request, index);
        // Removing the oldest blocks is allowed, so having none before this one is fine.
        if (change == null && !previous.isEmpty() && !previous.equals(seen.path("previous").asText())) {
            change = "an earlier `thinking` block";
        }
        if (change != null) {
            throw ApiError.invalid(at + ": " + INVALID + ". The block is bound to a different conversation. Remove the "
                    + "block, or set `thinking.block_binding.prefix_mismatch_behavior` to \"drop_block\". Content that "
                    + "preceded this block has changed since it was created, starting at " + change + ".");
        }
    }

    /** Whether the request goes on with an answer that was stopped by pause_turn. */
    static boolean endsWithPause(ApiRequest request) {
        if (request.messages().isEmpty()) return false;
        return request.messages().getLast().blocks("thinking").stream()
                .map(Signatures::open)
                .anyMatch(seen -> seen != null && seen.path("paused").asBoolean());
    }

    /** What the signature says, or null if it is not one of ours or if the text of the block was changed. */
    private static JsonNode open(JsonNode block) {
        String[] parts = block.path("signature").asText().split("\\.", 2);
        if (parts.length != 2 || !mac(parts[0], block.path("thinking").asText()).equals(parts[1])) return null;
        try {
            return JSON.readTree(Base64.getDecoder().decode(parts[0]));
        } catch (IOException e) {
            return null;
        }
    }

    private static String systemHash(ApiRequest request) {
        return hash(request.system().stream().map(ApiRequest::plain).collect(Collectors.joining("\n")));
    }

    /** The order of the tools does not matter to the check. For the cache it does. */
    private static String toolsHash(ApiRequest request) {
        return hash(request.tools().stream().map(ApiRequest::plain).sorted().collect(Collectors.joining("\n")));
    }

    /** Without thinking blocks. They have signatures of their own. */
    private static String messageHash(Message message) {
        return hash(message.role() + "\n" + message.content().stream()
                .filter(block -> !ApiRequest.isThinking(block))
                .map(ApiRequest::plain).collect(Collectors.joining("\n")));
    }

    private static String previousThinking(ApiRequest request, int beforeMessage) {
        for (Message message : request.messages().subList(0, beforeMessage).reversed()) {
            List<JsonNode> thinking = message.blocks("thinking");
            if (!thinking.isEmpty()) return hash(thinking.getLast().path("signature").asText());
        }
        return "";
    }

    private static String mac(String payload, String thinking) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(KEY, "HmacSHA256"));
            byte[] bytes = mac.doFinal((payload + "\n" + thinking).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
