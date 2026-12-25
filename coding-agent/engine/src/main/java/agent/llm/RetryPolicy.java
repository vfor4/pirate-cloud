package agent.llm;

import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicRetryableException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.ErrorType;
import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Decides whether a failed model call is worth another try, and how long to wait first. The SDK's own retries are
 * switched off, so that every attempt is visible in the trace.
 */
public record RetryPolicy(int maxAttempts, Duration firstWait, Duration maxWait) {

    public static final RetryPolicy DEFAULT = new RetryPolicy(5, Duration.ofSeconds(1), Duration.ofSeconds(30));

    /** If the server asks for more than this, the user should decide, not a sleeping program. */
    private static final Duration LONGEST_SERVER_WAIT = Duration.ofMinutes(2);

    private static final Set<ErrorType> TEMPORARY = Set.of(
            ErrorType.OVERLOADED_ERROR, ErrorType.RATE_LIMIT_ERROR, ErrorType.API_ERROR, ErrorType.TIMEOUT_ERROR);

    /** Empty means: give up. */
    public Optional<Duration> waitAfter(int failedAttempt, Throwable error) {
        if (failedAttempt >= maxAttempts || !isTemporary(error)) return Optional.empty();
        Optional<Duration> serverWait = serverWait(error);
        if (serverWait.isPresent()) return serverWait.filter(wait -> wait.compareTo(LONGEST_SERVER_WAIT) <= 0);

        long exponential = firstWait.toMillis() << Math.min(failedAttempt - 1, 20);
        long capped = Math.min(exponential, maxWait.toMillis());
        // Random waits, so that many clients that failed together do not all come back together.
        return Optional.of(Duration.ofMillis(capped / 2 + ThreadLocalRandom.current().nextLong(capped / 2 + 1)));
    }

    private static boolean isTemporary(Throwable error) {
        if (error instanceof StreamBrokenException broken) return broken.isWorthRetrying();
        if (error instanceof AnthropicServiceException service) {
            // This comes as a 429, but waiting a few seconds does not raise a monthly spend limit.
            if (service.errorCode().filter("enforced_spend_limit_reached"::equals).isPresent()) return false;
            Optional<String> serverSays = header(service, "x-should-retry");
            if (serverSays.isPresent()) return serverSays.get().equalsIgnoreCase("true");
            int status = service.statusCode();
            if (status == 408 || status == 409 || status == 429 || status >= 500) return true;
            // Once a stream has started, errors arrive with status 200. Then only the type tells what happened.
            return status == 200 && service.type().filter(TEMPORARY::contains).isPresent();
        }
        if (error instanceof AnthropicIoException || error instanceof AnthropicRetryableException) return true;
        if (error instanceof IOException) return true;
        return error.getCause() != null && isTemporary(error.getCause());
    }

    private static Optional<Duration> serverWait(Throwable error) {
        if (!(error instanceof AnthropicServiceException service)) return Optional.empty();
        return header(service, "retry-after").flatMap(value -> {
            try {
                return Optional.of(Duration.ofMillis((long) (Double.parseDouble(value) * 1000)));
            } catch (NumberFormatException e) {
                return Optional.empty(); // the header may also hold a date. Then our own waiting time is good enough.
            }
        });
    }

    private static Optional<String> header(AnthropicServiceException error, String name) {
        return error.headers().values(name).stream().findFirst();
    }
}
