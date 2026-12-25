package agent.llm;

import agent.loop.CancelToken;
import agent.message.Msg;
import agent.trace.TraceEntry;
import agent.trace.Tracer;
import com.anthropic.client.AnthropicClientAsync;
import com.anthropic.core.http.AsyncStreamResponse;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.helpers.MessageAccumulator;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.RawMessageStreamEvent;
import com.anthropic.models.messages.ThinkingDelta;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * The real model. Uses the SDK for HTTP and types, and adds what a harness needs: visible retries, time limits, a
 * cancel that works at any moment, cost and tracing.
 *
 * <p>The SDK client must be created with {@code maxRetries(0)}. Otherwise both would retry and failures multiply.
 */
public final class AnthropicLlmClient implements LlmClient {

    /**
     * @param effort how hard the model thinks: low, medium, high, xhigh or max
     * @param idleTimeout longest silence before we assume that the connection is dead
     * @param totalTimeout longest time for one answer, even if data keeps coming
     */
    public record Settings(
            String model, String effort, long maxOutputTokens, Duration idleTimeout, Duration totalTimeout) {}

    /** What the SDK's threads put into the queue for our thread. */
    private sealed interface Signal {
        record Event(RawMessageStreamEvent event) implements Signal {}

        record End(Optional<Throwable> error) implements Signal {}

        record Cancelled() implements Signal {}
    }

    private final AnthropicClientAsync client;
    private final Settings settings;
    private final SdkMapper mapper;
    private final PriceTable prices;
    private final RetryPolicy retries;
    private final Tracer tracer;

    public AnthropicLlmClient(
            AnthropicClientAsync client, Settings settings, PriceTable prices, RetryPolicy retries, Tracer tracer) {
        prices.cost(settings.model(), 0, 0, 0, 0); // fail now, not after the first paid answer
        this.client = client;
        this.settings = settings;
        this.mapper = new SdkMapper(settings.model(), settings.effort(), settings.maxOutputTokens());
        this.prices = prices;
        this.retries = retries;
        this.tracer = tracer;
    }

    @Override
    public LlmResponse stream(LlmRequest request, StreamListener listener, CancelToken cancel) {
        MessageCreateParams params = mapper.toParams(request);
        for (int attempt = 1; ; attempt++) {
            try {
                return attempt(attempt, params, listener, cancel);
            } catch (CancelledException e) {
                throw e;
            } catch (RuntimeException e) {
                Duration wait = retries.waitAfter(attempt, e).orElseThrow(() -> new LlmException(describe(e), e));
                listener.onRetry(describe(e) + ". Trying again in " + Math.ceilDiv(wait.toMillis(), 1000) + " s.");
                if (cancel.sleep(wait)) throw new CancelledException("");
            }
        }
    }

    private LlmResponse attempt(int attempt, MessageCreateParams params, StreamListener listener, CancelToken cancel) {
        JsonNode requestJson = SdkMapper.JSON.valueToTree(params._body());
        long start = System.nanoTime();
        try {
            Message message = receive(params, listener, cancel);
            Usage usage = usageOf(message);
            tracer.record(new TraceEntry.ModelCall(attempt, requestJson, SdkMapper.JSON.valueToTree(message), null,
                    usage.costUsd(), millisSince(start)));
            Msg.Assistant answer = mapper.toAssistant(message, usage.contextTokens());
            return new LlmResponse(answer, SdkMapper.toStopReason(message), SdkMapper.stopDetail(message), usage);
        } catch (RuntimeException e) {
            tracer.record(
                    new TraceEntry.ModelCall(attempt, requestJson, null, describe(e), 0, millisSince(start)));
            throw e;
        }
    }

    /**
     * The SDK delivers events on its own threads. They only fill a queue, and this thread empties it. That way the
     * listener is never called after we returned, and one wait covers new data, silence and cancel.
     */
    private Message receive(MessageCreateParams params, StreamListener listener, CancelToken cancel) {
        BlockingQueue<Signal> queue = new LinkedBlockingQueue<>();
        MessageAccumulator accumulator = MessageAccumulator.create();
        StringBuilder shownText = new StringBuilder();
        boolean complete = false;
        long deadline = System.nanoTime() + settings.totalTimeout().toNanos();

        AsyncStreamResponse<RawMessageStreamEvent> stream = client.messages().createStreaming(params);
        try (var ignored = cancel.onCancel(() -> queue.add(new Signal.Cancelled()))) {
            stream.subscribe(new AsyncStreamResponse.Handler<>() {
                @Override
                public void onNext(RawMessageStreamEvent event) {
                    queue.add(new Signal.Event(event));
                }

                @Override
                public void onComplete(Optional<Throwable> error) {
                    queue.add(new Signal.End(error));
                }
            });
            while (true) {
                Signal signal = queue.poll(settings.idleTimeout().toMillis(), TimeUnit.MILLISECONDS);
                if (cancel.isCancelled()) throw new CancelledException(shownText.toString());
                switch (signal) {
                    case null -> throw new StreamBrokenException(
                            "No data for " + settings.idleTimeout().toSeconds() + " s", true);
                    case Signal.Cancelled c -> throw new CancelledException(shownText.toString());
                    case Signal.Event(RawMessageStreamEvent event) -> {
                        accumulator.accumulate(event);
                        event.contentBlockDelta().flatMap(delta -> delta.delta().text()).ifPresent(delta -> {
                            shownText.append(delta.text());
                            listener.onText(delta.text());
                        });
                        event.contentBlockDelta().flatMap(delta -> delta.delta().thinking())
                                .map(ThinkingDelta::thinking)
                                .filter(text -> !text.isEmpty()) // empty ones only say that the server is alive
                                .ifPresent(listener::onThinking);
                        complete |= event.isMessageStop();
                    }
                    case Signal.End(Optional<Throwable> error) -> {
                        if (error.isPresent()) throw unwrap(error.get());
                        if (!complete) throw new StreamBrokenException("The answer ended too early", true);
                        return accumulator.message();
                    }
                }
                if (System.nanoTime() > deadline) {
                    throw new StreamBrokenException(
                            "The answer took longer than " + settings.totalTimeout().toMinutes() + " min", false);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancelledException(shownText.toString());
        } finally {
            stream.close();
        }
    }

    private Usage usageOf(Message message) {
        var usage = message.usage();
        long cacheRead = usage.cacheReadInputTokens().orElse(0L);
        long cacheWrite = usage.cacheCreationInputTokens().orElse(0L);
        double cost = prices.cost(settings.model(), usage.inputTokens(), usage.outputTokens(), cacheRead, cacheWrite);
        return new Usage(usage.inputTokens(), usage.outputTokens(), cacheRead, cacheWrite, cost);
    }

    private static RuntimeException unwrap(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        return error instanceof RuntimeException runtime ? runtime : new RuntimeException(error.toString(), error);
    }

    private static String describe(RuntimeException error) {
        if (error instanceof AnthropicServiceException service) {
            String type = service.type().map(Object::toString).orElse("error");
            String text = service.apiMessage().orElse("no details");
            String id = service.requestId().map(value -> ", request " + value).orElse("");
            // The SDK also sends a request if it found no key at all, so this is where a missing key shows up.
            String hint = service.statusCode() == 401 ? " Check the environment variable ANTHROPIC_API_KEY." : "";
            return "API " + type + " (HTTP " + service.statusCode() + id + "): " + text + hint;
        }
        return error.getMessage() == null ? error.toString() : error.getMessage();
    }

    private static long millisSince(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }
}
