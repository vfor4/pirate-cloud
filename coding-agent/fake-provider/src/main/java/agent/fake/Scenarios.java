package agent.fake;

import static agent.fake.Answer.call;
import static agent.fake.Answer.calls;
import static agent.fake.Answer.says;

import agent.fake.Answer.Delivery;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * What the fake model can do. Type {@code #name} in the agent to choose one.
 *
 * <p>A scenario gets the state of the conversation and returns the next answer, or throws an {@link ApiError}. It must
 * also have an answer for steps after its end, because a stop hook can send the agent back to work.
 */
final class Scenarios {

    private interface Script {
        Answer next(Turn turn);
    }

    private record Scenario(String about, Script script) {}

    private static final Pattern CHOICE = Pattern.compile("^\\s*#([a-z][a-z-]*)\\s*(.*)", Pattern.DOTALL);
    private static final String FILES = "**/*.{java,ts,js,py,md,txt,json,sh}";
    private static final String DEMO = "fake-demo.txt";

    private final Map<String, Scenario> all = new LinkedHashMap<>();

    Scenarios() {
        normalWork();
        stopReasons();
        limits();
        historyAndCache();
        failures();
    }

    Answer next(Turn turn) {
        if (turn.wantsSummary()) return says("""
                Goal: try the harness with the fake model.
                Decisions: none.
                Files changed: see the task.
                Failing tests: none known.
                Learned: this summary comes from the fake provider.
                Next steps: go on with the request.""");
        Scenario scenario = all.get(name(turn));
        return scenario == null ? says(help()) : scenario.script().next(turn);
    }

    /** The chosen scenario, or "help" if there is none with this name. */
    String name(Turn turn) {
        Matcher choice = CHOICE.matcher(turn.text());
        return choice.matches() && all.containsKey(choice.group(1)) ? choice.group(1) : "help";
    }

    private static String argument(Turn turn) {
        Matcher choice = CHOICE.matcher(turn.text());
        return choice.matches() ? choice.group(2).strip() : "";
    }

    String help() {
        return "I am a fake model. Start your message with one of these:\n" + all.entrySet().stream()
                .map(entry -> "  %-18s %s".formatted("#" + entry.getKey(), entry.getValue().about()))
                .collect(Collectors.joining("\n"));
    }

    private void add(String name, String about, Script script) {
        all.put(name, new Scenario(about, script));
    }

    // ---- normal work ----

    private void normalWork() {
        add("hello", "a plain answer", turn -> says("Hello from the fake model. You wrote: " + turn.text()));

        add("tools", "Glob, then Read, then an answer", turn -> switch (turn.step()) {
            case 0 -> calls(call("Glob", Map.of("pattern", FILES))).saying("Let me look around.");
            case 1 -> turn.failed(0) || turn.result(0).startsWith("No files")
                    ? says("I found no file to read.")
                    : calls(call("Read", Map.of("path", firstLines(turn, 1).getFirst())));
            default -> says("I read a file. It starts with: " + turn.quote(0));
        });

        add("parallel", "three Read calls in one step", turn -> switch (turn.step()) {
            case 0 -> calls(call("Glob", Map.of("pattern", FILES)));
            case 1 -> turn.failed(0) || turn.result(0).startsWith("No files")
                    ? says("I found no file to read.")
                    : calls(firstLines(turn, 3).stream().map(path -> call("Read", Map.of("path", path)))
                            .toArray(JsonNode[]::new));
            default -> says("I got " + turn.results().size() + " results in one message:\n" + quotes(turn));
        });

        add("edit", "writes, edits and prints " + DEMO + ", asks for your approval", turn -> switch (turn.step()) {
            // The first time this fails, because the file does not exist. The second time Write needs it.
            case 0 -> calls(call("Read", Map.of("path", DEMO)));
            case 1 -> calls(call("Write", Map.of("path", DEMO, "content", "one\ntwo\nthree\n")));
            case 2 -> calls(call("Edit", Map.of("path", DEMO, "oldText", "two", "newText", "TWO")));
            case 3 -> calls(call("Bash", Map.of("command", "cat " + DEMO)));
            default -> says("Done. The last command gave: " + turn.result(0).strip().replace("\n", " / "));
        });

        add("fix", "really fixes the bug in a copy of samples/price", turn -> switch (turn.step()) {
            case 0 -> calls(call("Read", Map.of("path", "Price.java")), call("Read", Map.of("path", "PriceTest.java")));
            case 1 -> turn.failed(0)
                    ? says("There is no Price.java here. Start the agent in a copy of samples/price.")
                    : calls(call("Bash", Map.of("command", "bash test.sh"))).saying("First I run the test.");
            case 2 -> calls(call("Edit", Map.of("path", "Price.java", "oldText", "quantity > BULK_QUANTITY",
                    "newText", "quantity >= BULK_QUANTITY"))).saying("The limit itself must count too.");
            case 3 -> calls(call("Bash", Map.of("command", "bash test.sh")));
            default -> says("I changed > to >= in Price.java. The test says: " + turn.quote(0));
        });

        add("todo", "a task list that makes progress", turn -> switch (turn.step()) {
            case 0 -> calls(todos("in_progress", "pending"));
            case 1 -> calls(todos("done", "in_progress"));
            case 2 -> calls(todos("done", "done"));
            default -> says("Both tasks are done.");
        });

        add("agent", "starts two helpers at the same time", turn -> switch (turn.step()) {
            case 0 -> calls(call("Agent", Map.of("title", "First search", "task", "#helper one")),
                    call("Agent", Map.of("title", "Second search", "task", "#helper two")));
            default -> says("The helpers say:\n" + quotes(turn));
        });
        add("helper", "what the helpers of #agent do", turn -> switch (turn.step()) {
            case 0 -> calls(call("Glob", Map.of("pattern", FILES)));
            default -> says("Helper " + argument(turn) + " found " + turn.result(0).lines().count() + " lines.");
        });

        add("tool-errors", "four wrong calls: no such tool, no path, outside the project, a secret file",
                turn -> switch (turn.step()) {
                    case 0 -> calls(call("DoesNotExist", Map.of()), call("Read", Map.of()),
                            call("Read", Map.of("path", "../outside.txt")), call("Read", Map.of("path", ".env")));
                    default -> says("All four came back as errors, and the conversation goes on:\n" + quotes(turn));
                });

        add("call", "any tool you want: #call Read {\"path\": \"README.md\"}", turn -> {
            if (turn.step() > 0) return says("The tool returned: " + turn.quote(0));
            String[] words = argument(turn).split("\\s+", 2);
            try {
                JsonNode input = ApiRequest.JSON.readTree(words.length == 2 ? words[1] : "{}");
                if (words[0].isEmpty() || !input.isObject()) return says("Use it like this: #call Read {\"path\": \"a.txt\"}");
                return calls(call(words[0], input));
            } catch (JsonProcessingException e) {
                return says("This is not valid JSON: " + words[1]);
            }
        });
    }

    // ---- every way an answer can end ----

    private void stopReasons() {
        add("cut-text", "max_tokens in the middle of a text, then it goes on", turn -> turn.step() == 0
                ? says("This sentence is cut off in the").stop("max_tokens")
                : says("middle, and here is the rest."));
        add("cut-call", "max_tokens in the middle of a tool call. It must not run", turn -> turn.step() == 0
                ? calls(call("Write", Map.of("path", DEMO, "content", "This text is too long for the output limit.")))
                        .stop("max_tokens").delivered(Delivery.HALF_A_CALL)
                : says("I give up on the long file."));
        add("cut-always", "max_tokens every time. The agent has to stop it",
                turn -> says("Part " + (turn.step() + 1) + " of a text without").stop("max_tokens"));
        add("pause", "pause_turn, then it goes on", turn -> turn.step() == 0
                ? says("I need a break.").stop("pause_turn")
                : says("And now the rest."));
        add("refusal", "the model refuses to answer", turn -> says("I cannot").stop("refusal", "cyber"));
        add("empty", "an answer without any content", turn -> says("").withoutContent());
        add("schema-failed", "stop reason schema_enforcement_failed",
                turn -> says("{\"half\":").stop("schema_enforcement_failed"));
        add("unknown-stop", "a stop reason that does not exist yet", turn -> says("Hm.").stop("brand_new_reason"));
    }

    // ---- limits of the harness ----

    private void limits() {
        add("repeat", "the same call again and again, until the agent stops it",
                turn -> calls(call("Glob", Map.of("pattern", "*"))));
        add("endless", "always one more call, until the limit of steps",
                turn -> calls(call("Glob", Map.of("pattern", "*.step" + turn.step()))));
        add("expensive", "64000 output tokens per step, until the limit of cost",
                turn -> calls(call("Glob", Map.of("pattern", "*.step" + turn.step()))).pretending(0, 64_000));
        add("compact", "claims 170000 tokens, so the agent asks for a summary", turn -> {
            if (turn.compacted()) return says("I went on after the summary.");
            return turn.step() == 0
                    ? calls(call("Glob", Map.of("pattern", "*"))).pretending(170_000, 0)
                    : says("There was no summary. Is the limit of the agent higher than 170000 tokens?");
        });
        add("context-full", "the context window is full, so the agent needs a summary", turn -> turn.compacted()
                ? says("Now it fits.")
                : says("There is no room for").stop("model_context_window_exceeded"));
    }

    // ---- history and cache ----

    private void historyAndCache() {
        add("cache", "three steps, then it tells what came from the cache", turn -> turn.step() < 3
                ? calls(call("Glob", Map.of("pattern", "*.cache" + turn.step())))
                : says("Of the last request, %d tokens came from the cache, %d were stored and %d were neither."
                        .formatted(turn.tokens().cacheRead(), turn.tokens().write5m() + turn.tokens().write1h(),
                                turn.tokens().input())));
        add("bad-signature", "a damaged signature. The next request gets a 400", turn -> turn.step() == 0
                ? calls(call("Glob", Map.of("pattern", "*"))).signed(Signatures.Kind.DAMAGED)
                : says("The server did not check the signature. This is a bug in the fake provider."));
        add("changed-history", "a signature for another conversation. The next request gets a 400",
                turn -> turn.step() == 0
                        ? calls(call("Glob", Map.of("pattern", "*"))).signed(Signatures.Kind.OTHER_CONVERSATION)
                        : says("The server did not check the signature. This is a bug in the fake provider."));
    }

    // ---- errors and bad connections ----

    private void failures() {
        add("overloaded", "HTTP 529 twice, then it works", turn -> {
            if (turn.attempt() <= 2) throw new ApiError(529, "overloaded_error", "Overloaded");
            return says("It worked at attempt " + turn.attempt() + ".");
        });
        add("rate-limit", "HTTP 429 with retry-after 3, then it works", turn -> {
            if (turn.attempt() == 1) throw rateLimit("3");
            return says("It worked after the wait.");
        });
        add("rate-limit-long", "HTTP 429 with retry-after 600. Too long to wait", turn -> {
            throw rateLimit("600");
        });
        add("spend-limit", "HTTP 429 because the money is gone. Trying again is useless", turn -> {
            throw new ApiError(429, "rate_limit_error", "You have reached your API usage limits.",
                    "enforced_spend_limit_reached", Map.of());
        });
        add("server-error", "HTTP 500 once, then it works", turn -> {
            if (turn.attempt() == 1) throw new ApiError(500, "api_error", "Internal server error");
            return says("It worked at the second attempt.");
        });
        add("no-retry", "HTTP 500 with x-should-retry: false", turn -> {
            throw new ApiError(500, "api_error", "Internal server error", null, Map.of("x-should-retry", "false"));
        });
        add("bad-key", "HTTP 401", turn -> {
            throw new ApiError(401, "authentication_error", "invalid x-api-key");
        });
        add("bad-request", "HTTP 400", turn -> {
            throw ApiError.invalid("The fake provider rejects this request because you asked for it.");
        });
        add("dropped", "the connection breaks in the middle, then it works", turn -> once(turn, Delivery.DROPPED));
        add("stream-error", "an error event in the middle, then it works", turn -> once(turn, Delivery.ERROR_EVENT));
        add("silence", "no data at all, then it works. The agent waits 180 s by default",
                turn -> once(turn, Delivery.SILENT));
        add("slow", "about 30 seconds of text, so that you can press stop", turn -> says(
                IntStream.rangeClosed(1, 60).mapToObj(i -> "word" + i).collect(Collectors.joining(" ")))
                .delivered(Delivery.SLOW));
    }

    private static Answer once(Turn turn, Delivery problem) {
        return turn.attempt() == 1
                ? says("This text will never be complete, because something goes wrong here.").delivered(problem)
                : says("It worked at attempt " + turn.attempt() + ".");
    }

    private static ApiError rateLimit(String seconds) {
        return new ApiError(429, "rate_limit_error", "This request would exceed your organization's rate limit.", null,
                Map.of("retry-after", seconds));
    }

    // ---- helpers ----

    private static List<String> firstLines(Turn turn, int count) {
        return turn.result(0).lines().filter(line -> !line.startsWith("[")).limit(count).toList();
    }

    private static String quotes(Turn turn) {
        return IntStream.range(0, turn.results().size()).mapToObj(i -> "- " + turn.quote(i))
                .collect(Collectors.joining("\n"));
    }

    private static JsonNode todos(String first, String second) {
        return call("TodoWrite", Map.of("items", List.of(
                Map.of("text", "Look at the project", "status", first),
                Map.of("text", "Tell the user", "status", second))));
    }
}
