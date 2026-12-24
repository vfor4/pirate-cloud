package harness;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.*;
import java.util.List;
import java.util.stream.Collectors;

/** The only class that talks to the model. Everything else in this project is "the harness". */
class Llm {
    static final String DEFAULT_MODEL = "claude-opus-5-6";

    private final AnthropicClient client;
    private final String model;
    private long input, cacheRead, cacheWrite, output;

    Llm(AnthropicClient client, String model) {
        this.client = client;
        this.model = model;
    }

    /** Reads ANTHROPIC_API_KEY from the environment. */
    static Llm fromEnv() {
        return new Llm(AnthropicOkHttpClient.fromEnv(),
                System.getenv().getOrDefault("HARNESS_MODEL", DEFAULT_MODEL));
    }

    /** One model call. The API is stateless, so the whole history is sent every time. */
    Message send(String system, List<Tool> tools, List<MessageParam> history, boolean allowTools) {
        var params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(16_000L)
                .system(system)
                .messages(history)
                // Quality/cost knob: LOW, MEDIUM, HIGH, XHIGH, MAX.
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.MEDIUM).build())
                // Prompt caching: an unchanged prefix (tools, system, old messages) is billed at a discount.
                // This is why the harness only ever appends to the history.
                .cacheControl(CacheControlEphemeral.builder().build());
        tools.forEach(params::addTool);
        if (!tools.isEmpty() && !allowTools) params.toolChoice(ToolChoiceNone.builder().build());

        Message reply = client.messages().create(params.build());
        count(reply.usage());
        return reply;
    }

    /** A single question with no tools and no history: the building block for Workflows. */
    String ask(String system, String prompt) {
        Message reply = send(system, List.of(), List.of(user(prompt)), false);
        StopReason stop = reply.stopReason().orElse(null);
        if (!StopReason.END_TURN.equals(stop)) throw new IllegalStateException("Model stopped early: " + stop);
        return text(reply);
    }

    static MessageParam user(String text) {
        return MessageParam.ofUser(text);
    }

    static String text(Message reply) {
        return reply.content().stream()
                .flatMap(block -> block.text().stream())
                .map(TextBlock::text)
                .collect(Collectors.joining("\n"));
    }

    /** How many tokens the model had to read for this reply, cached or not. */
    static long contextSize(Message reply) {
        Usage u = reply.usage();
        return u.inputTokens() + u.cacheReadInputTokens().orElse(0L) + u.cacheCreationInputTokens().orElse(0L);
    }

    private synchronized void count(Usage u) {
        input += u.inputTokens();
        cacheRead += u.cacheReadInputTokens().orElse(0L);
        cacheWrite += u.cacheCreationInputTokens().orElse(0L);
        output += u.outputTokens();
    }

    synchronized long totalTokens() {
        return input + cacheRead + cacheWrite + output;
    }

    synchronized String usage() {
        return "tokens: input=%d cache-read=%d cache-write=%d output=%d".formatted(input, cacheRead, cacheWrite, output);
    }
}
