package agent.fake;

import static agent.fake.ApiRequest.JSON;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * A server on this computer that behaves like the Messages API, so that you can try the agent without paying.
 * There is no model behind it: {@link Scenarios} decides what to answer.
 *
 * <p>Read {@link #answer} first. It shows what happens to a request, in the same order as in the real API: check the
 * key, the rules and the signatures, look into the cache, then answer.
 */
public final class FakeProvider implements AutoCloseable {

    private static final Duration SILENCE = Duration.ofMinutes(10);
    private static final String HELP = """
            Usage: fake-provider [options]
              --port <number>           default 8787
              --cache-seconds <number>  how long the cache keeps something, default 300 like the real one
              --pause-ms <number>       time between two words of an answer, default 20""";

    /** @param port 0 for any free one */
    public record Options(int port, Duration cacheLife, long pauseMillis) {
        static Options parse(String[] args) {
            int port = 8787;
            long cacheSeconds = 300;
            long pause = 20;
            for (int i = 0; i < args.length; i += 2) {
                if (i + 1 == args.length) throw new IllegalArgumentException(args[i] + " needs a value");
                int value = Integer.parseInt(args[i + 1]);
                if (value < 0) throw new IllegalArgumentException(args[i] + " must not be negative");
                switch (args[i]) {
                    case "--port" -> port = value;
                    case "--cache-seconds" -> cacheSeconds = value;
                    case "--pause-ms" -> pause = value;
                    default -> throw new IllegalArgumentException("Unknown option " + args[i]);
                }
            }
            return new Options(port, Duration.ofSeconds(cacheSeconds), pause);
        }
    }

    private final Scenarios scenarios = new Scenarios();
    private final PromptCache cache;
    private final Options options;
    private final PrintStream log;
    private final HttpServer server;
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicInteger counter = new AtomicInteger();
    /** How often a request failed, by the hash of its body. A retry sends exactly the same body again. */
    private final Map<String, Integer> failures = new ConcurrentHashMap<>();

    public FakeProvider(Options options, PrintStream log) throws IOException {
        this.options = options;
        this.log = log;
        this.cache = new PromptCache(options.cacheLife(), Clock.systemUTC());
        // Only programs on this computer can reach it.
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), options.port()), 0);
        server.setExecutor(threads);
        server.createContext("/", this::handle);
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

    public static void main(String[] args) {
        if (Arrays.asList(args).contains("--help")) {
            System.out.println(HELP);
            return;
        }
        try {
            var provider = new FakeProvider(Options.parse(args), System.out);
            System.out.println("""
                    The fake provider listens on %s. Press Ctrl+C to stop it.

                    In the terminal of the agent (PowerShell):
                      $env:ANTHROPIC_BASE_URL = "%s"
                      $env:ANTHROPIC_API_KEY = "fake"

                    %s
                    """.formatted(provider.url(), provider.url(), provider.scenarios.help()));
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage() + "\n" + HELP);
            System.exit(2);
        }
    }

    // ---- one request ----

    private void handle(HttpExchange exchange) {
        String line = "#" + counter.incrementAndGet() + "  ";
        String requestId = "req_fake_" + UUID.randomUUID().toString().substring(0, 8);
        exchange.getResponseHeaders().add("request-id", requestId);
        try (exchange) {
            try {
                line += answer(exchange);
            } catch (ApiError e) {
                line += "HTTP " + e.status + " " + e.type + ": " + e.getMessage();
                sendError(exchange, e, requestId);
            }
        } catch (AnswerStream.Broken e) {
            line += e.getMessage();
        } catch (IOException e) {
            line += "the agent closed the connection";
        } catch (InterruptedException e) {
            line += "the server stopped";
        } catch (RuntimeException e) {
            line += "bug in the fake provider: " + e;
            e.printStackTrace(log);
        }
        log.println(line);
    }

    /** @return what to write into the log */
    private String answer(HttpExchange exchange) throws IOException, InterruptedException {
        if (!exchange.getRequestURI().getPath().equals("/v1/messages") || !exchange.getRequestMethod().equals("POST")) {
            throw new ApiError(404, "not_found_error", "The fake provider only knows POST /v1/messages");
        }
        byte[] body = exchange.getRequestBody().readAllBytes();
        String key = checkHeaders(exchange);
        JsonNode json;
        try {
            json = JSON.readTree(body);
        } catch (IOException e) {
            throw ApiError.invalid("The request body is not valid JSON");
        }
        ApiRequest request = ApiRequest.of(json);
        RequestRules.check(request, Signatures.endsWithPause(request));
        Signatures.check(request);
        PromptCache.Plan plan = cache.plan(request, key);

        String same = ApiRequest.hash(new String(body, StandardCharsets.UTF_8));
        Turn turn = Turn.of(request, failures.getOrDefault(same, 0) + 1, plan.tokens());
        String about = "%s  %s, step %d  ".formatted(request.model(),
                turn.wantsSummary() ? "summary" : "#" + scenarios.name(turn), turn.step() + 1);
        Answer answer;
        try {
            answer = scenarios.next(turn);
        } catch (ApiError e) {
            failures.merge(same, 1, Integer::sum);
            throw e;
        }
        boolean goesWrong = switch (answer.delivery()) {
            case DROPPED, ERROR_EVENT, SILENT -> true;
            case NORMAL, SLOW, HALF_A_CALL -> false;
        };
        if (goesWrong) failures.merge(same, 1, Integer::sum);
        else failures.remove(same); // so that the same scenario fails again next time

        exchange.getResponseHeaders().add("content-type", "text/event-stream; charset=utf-8");
        exchange.sendResponseHeaders(200, 0);
        if (answer.delivery() == Answer.Delivery.SILENT) {
            exchange.getResponseBody().flush();
            Thread.sleep(SILENCE);
        }
        cache.store(plan); // others can use it from now on, not earlier
        var stream = new AnswerStream(exchange.getResponseBody(), answer, options.pauseMillis());
        stream.send(request, plan.tokens());
        PromptCache.Tokens tokens = plan.tokens();
        return about + "cache read %d, write %d, new %d, out %d -> %s%s".formatted(tokens.cacheRead(),
                tokens.write5m() + tokens.write1h(), tokens.input(), stream.outputTokens(), answer.stop(),
                answer.blocks().stream().filter(block -> ApiRequest.isType(block, "tool_use"))
                        .map(block -> " " + block.path("name").asText()).collect(Collectors.joining()));
    }

    private static String checkHeaders(HttpExchange exchange) {
        String key = exchange.getRequestHeaders().getFirst("x-api-key");
        if (key == null) key = exchange.getRequestHeaders().getFirst("authorization");
        if (key == null || key.isBlank()) {
            throw new ApiError(401, "authentication_error", "x-api-key header is required");
        }
        if (exchange.getRequestHeaders().getFirst("anthropic-version") == null) {
            throw ApiError.invalid("anthropic-version: header is required");
        }
        return key;
    }

    private static void sendError(HttpExchange exchange, ApiError error, String requestId) throws IOException {
        ObjectNode body = JSON.createObjectNode().put("type", "error");
        ObjectNode details = body.putObject("error").put("type", error.type).put("message", error.getMessage());
        if (error.errorCode != null) details.putObject("details").put("error_code", error.errorCode);
        body.put("request_id", requestId);
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().add("content-type", "application/json");
        error.headers.forEach(exchange.getResponseHeaders()::add);
        exchange.sendResponseHeaders(error.status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
