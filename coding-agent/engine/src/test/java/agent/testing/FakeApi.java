package agent.testing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;

/** A web server on this computer that answers like the Messages API. Free, and it can fail on command. */
public final class FakeApi implements AutoCloseable {

    private static final ObjectMapper JSON = new ObjectMapper();

    private interface Reply {
        void send(HttpExchange exchange) throws IOException;
    }

    public final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    /** Opens when a hanging reply has sent its part. */
    public final CountDownLatch hanging = new CountDownLatch(1);
    /** Opens when the client closed the connection of a hanging reply. */
    public final CountDownLatch disconnected = new CountDownLatch(1);

    private final BlockingQueue<Reply> replies = new LinkedBlockingQueue<>();
    private final HttpServer server;
    private final ExecutorService threads = Executors.newCachedThreadPool();

    public FakeApi() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(threads);
        server.createContext("/v1/messages", exchange -> {
            try (exchange) {
                requests.add(JSON.readTree(exchange.getRequestBody()));
                Reply reply = replies.poll();
                if (reply == null) reply = error(400, "invalid_request_error", "the test expected no more requests");
                reply.send(exchange);
            }
        });
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }

    // ---- replies ----

    public FakeApi streams(String... events) {
        replies.add(exchange -> startStream(exchange, events));
        return this;
    }

    public FakeApi fails(int status, String type, String message, String... headers) {
        replies.add(error(status, type, message, headers));
        return this;
    }

    /** Sends the events, if any, and then nothing more until the client goes away. */
    public FakeApi hangsAfter(String... events) {
        replies.add(exchange -> {
            if (events.length > 0) startStream(exchange, events);
            hanging.countDown();
            try {
                while (events.length > 0) { // a write fails once the client is gone
                    Thread.sleep(50);
                    exchange.getResponseBody().write(": still here\n\n".getBytes(StandardCharsets.UTF_8));
                    exchange.getResponseBody().flush();
                }
                Thread.sleep(60_000);
            } catch (IOException e) {
                disconnected.countDown();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        return this;
    }

    private static void startStream(HttpExchange exchange, String... events) throws IOException {
        exchange.getResponseHeaders().add("content-type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        for (String event : events) {
            String type = JSON.readTree(event).path("type").asText();
            exchange.getResponseBody()
                    .write(("event: " + type + "\ndata: " + event + "\n\n").getBytes(StandardCharsets.UTF_8));
            exchange.getResponseBody().flush();
        }
    }

    private static Reply error(int status, String type, String message, String... headers) {
        return exchange -> {
            byte[] body = JSON.writeValueAsBytes(
                    Map.of("type", "error", "error", Map.of("type", type, "message", message)));
            exchange.getResponseHeaders().add("content-type", "application/json");
            for (int i = 0; i < headers.length; i += 2) exchange.getResponseHeaders().add(headers[i], headers[i + 1]);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
        };
    }

    // ---- events ----

    public static final String START = """
            {"type":"message_start","message":{"id":"msg_1","type":"message","role":"assistant",\
            "model":"claude-sonnet-5-6","content":[],"stop_reason":null,"stop_sequence":null,"usage":{\
            "input_tokens":100,"cache_creation_input_tokens":2000,"cache_read_input_tokens":30000,\
            "output_tokens":1}}}""";
    public static final String STOP = "{\"type\":\"message_stop\"}";

    public static String end(String stopReason) {
        return """
                {"type":"message_delta","delta":{"stop_reason":"%s","stop_sequence":null},\
                "usage":{"output_tokens":400}}""".formatted(stopReason);
    }

    public static String error(String type) {
        return "{\"type\":\"error\",\"error\":{\"type\":\"%s\",\"message\":\"went wrong\"}}".formatted(type);
    }

    public static String[] text(int index, String... parts) {
        String[] deltas = new String[parts.length];
        for (int i = 0; i < parts.length; i++) {
            deltas[i] = "{\"type\":\"text_delta\",\"text\":" + JSON.valueToTree(parts[i]) + "}";
        }
        return block(index, "{\"type\":\"text\",\"text\":\"\"}", deltas);
    }

    public static String[] thinking(int index, String summary, String signature) {
        return block(index, "{\"type\":\"thinking\",\"thinking\":\"\",\"signature\":\"\"}",
                "{\"type\":\"thinking_delta\",\"thinking\":" + JSON.valueToTree(summary) + "}",
                "{\"type\":\"signature_delta\",\"signature\":\"" + signature + "\"}");
    }

    public static String[] toolUse(int index, String id, String tool, Map<String, ?> input) {
        String json = JSON.valueToTree(input).toString();
        int middle = json.length() / 2; // the real API also sends the input in pieces
        return block(index, "{\"type\":\"tool_use\",\"id\":\"%s\",\"name\":\"%s\",\"input\":{}}".formatted(id, tool),
                "{\"type\":\"input_json_delta\",\"partial_json\":" + JSON.valueToTree(json.substring(0, middle)) + "}",
                "{\"type\":\"input_json_delta\",\"partial_json\":" + JSON.valueToTree(json.substring(middle)) + "}");
    }

    private static String[] block(int index, String start, String... deltas) {
        String[] events = new String[deltas.length + 2];
        events[0] = "{\"type\":\"content_block_start\",\"index\":%d,\"content_block\":%s}".formatted(index, start);
        for (int i = 0; i < deltas.length; i++) {
            events[i + 1] = "{\"type\":\"content_block_delta\",\"index\":%d,\"delta\":%s}".formatted(index, deltas[i]);
        }
        events[events.length - 1] = "{\"type\":\"content_block_stop\",\"index\":%d}".formatted(index);
        return events;
    }

    /** Joins single events and groups of events into one list. */
    public static String[] stream(Object... parts) {
        var events = new java.util.ArrayList<String>();
        for (Object part : parts) {
            if (part instanceof String[] many) events.addAll(List.of(many));
            else events.add((String) part);
        }
        return events.toArray(String[]::new);
    }

    /** A complete answer that only contains text. */
    public static String[] answer(String... textParts) {
        return stream(START, text(0, textParts), end("end_turn"), STOP);
    }
}
