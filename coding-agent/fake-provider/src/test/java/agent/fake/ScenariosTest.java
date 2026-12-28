package agent.fake;

import static org.junit.jupiter.api.Assertions.*;

import agent.AgentFactory;
import agent.config.Config;
import agent.llm.AnthropicLlmClient;
import agent.llm.PriceTable;
import agent.llm.RetryPolicy;
import agent.loop.CancelToken;
import agent.loop.TurnEnd;
import agent.loop.TurnResult;
import agent.permission.Approver;
import agent.permission.Mode;
import agent.session.AgentSession;
import agent.trace.FileTracer;
import agent.ui.AgentEvent;
import com.anthropic.client.okhttp.AnthropicOkHttpClientAsync;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The real agent, with the real SDK, against the fake server. */
@Timeout(60)
class ScenariosTest {

    @TempDir Path temp;
    private Path project;
    private FakeProvider provider;
    private final ByteArrayOutputStream log = new ByteArrayOutputStream();
    private final List<AgentEvent> events = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        project = Files.createDirectories(temp.resolve("project"));
        try (var files = Files.list(Path.of("../samples/price"))) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Files.copy(file, project.resolve(file.getFileName()));
            }
        }
        provider = new FakeProvider(new FakeProvider.Options(0, Duration.ofMinutes(5), 0),
                new PrintStream(log, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void stop() {
        provider.close();
    }

    private AgentSession open(String resume) throws IOException {
        Config config = Config.load(null);
        var setup = new AgentFactory.Setup(config, project, temp.resolve("home"), Mode.ACCEPT_EDITS, List.of(),
                request -> new Approver.AllowOnce(), events::add, FileTracer.Listener.NONE, resume);
        // Like the real connection, but with short waits.
        return AgentFactory.open(setup, (model, tracer) -> new AnthropicLlmClient(
                AnthropicOkHttpClientAsync.builder().apiKey("fake").baseUrl(provider.url()).maxRetries(0).build(),
                new AnthropicLlmClient.Settings(model, "medium", 64_000, Duration.ofSeconds(1), Duration.ofMinutes(1)),
                new PriceTable(config.prices()), new RetryPolicy(5, Duration.ofMillis(10), Duration.ofMillis(20)), tracer));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            hello           | COMPLETED     | 1  | Hello from the fake model
            tools           | COMPLETED     | 3  | I read a file
            parallel        | COMPLETED     | 3  | I got 3 results
            edit            | COMPLETED     | 5  | one / TWO / three
            fix             | COMPLETED     | 5  | All tests passed
            todo            | COMPLETED     | 4  | Both tasks are done
            agent           | COMPLETED     | 2  | Helper two found
            tool-errors     | COMPLETED     | 2  | no tool named 'DoesNotExist'
            cut-text        | COMPLETED     | 2  | here is the rest
            cut-call        | COMPLETED     | 2  | I give up
            cut-always      | OUTPUT_LIMIT  | 3  | output limit
            pause           | COMPLETED     | 2  | And now the rest
            refusal         | REFUSED       | 1  | cyber
            empty           | COMPLETED     | 1  | no answer
            schema-failed   | ERROR         | 1  | SCHEMA_ENFORCEMENT_FAILED
            unknown-stop    | ERROR         | 1  | brand_new_reason
            repeat          | REPEATED_CALL | 3  | repeating the same Glob
            endless         | MAX_STEPS     | 50 | 50 steps
            expensive       | MAX_COST      | 4  | cost limit
            compact         | COMPLETED     | 2  | went on after the summary
            context-full    | COMPLETED     | 2  | Now it fits
            cache           | COMPLETED     | 4  | came from the cache
            bad-signature   | ERROR         | 1  | Invalid `signature`
            changed-history | ERROR         | 1  | bound to a different conversation
            overloaded      | COMPLETED     | 1  | attempt 3
            rate-limit      | COMPLETED     | 1  | after the wait
            rate-limit-long | ERROR         | 0  | rate limit
            spend-limit     | ERROR         | 0  | usage limits
            server-error    | COMPLETED     | 1  | second attempt
            no-retry        | ERROR         | 0  | Internal server error
            bad-key         | ERROR         | 0  | invalid x-api-key
            bad-request     | ERROR         | 0  | HTTP 400
            dropped         | COMPLETED     | 1  | attempt 2
            stream-error    | COMPLETED     | 1  | attempt 2
            silence         | COMPLETED     | 1  | attempt 2
            """)
    void theAgentHandles(String name, TurnEnd end, int steps, String text) throws Exception {
        try (AgentSession session = open(null)) {
            TurnResult result = session.runTurn("#" + name, new CancelToken());
            assertEquals(end, result.end(), result.text() + "\n" + log);
            assertEquals(steps, result.steps(), log.toString());
            assertTrue(result.text().contains(text), result.text());
        }
    }

    @Test
    void anyToolCanBeCalled() throws Exception {
        try (AgentSession session = open(null)) {
            TurnResult result = session.runTurn("#call Read {\"path\": \"Price.java\"}", new CancelToken());
            assertTrue(result.text().contains("The price of an order"), result.text());
        }
    }

    @Test
    void aBrokenSignatureStaysUntilYouRewind() throws Exception {
        try (AgentSession session = open(null)) {
            session.runTurn("#bad-signature", new CancelToken());
            assertEquals(TurnEnd.ERROR, session.runTurn("#hello", new CancelToken()).end());
            session.rewind(1);
            assertEquals(TurnEnd.COMPLETED, session.runTurn("#hello", new CancelToken()).end());
        }
    }

    @Test
    void aChangedTranscriptIsNoticedAfterResume() throws Exception {
        String id;
        try (AgentSession session = open(null)) {
            session.runTurn("#tools", new CancelToken());
            id = session.id();
        }
        try (AgentSession session = open(id)) {
            TurnResult result = session.runTurn("#hello", new CancelToken());
            assertEquals(TurnEnd.COMPLETED, result.end(), result.text());
        }
        Path transcript = temp.resolve("home/sessions").resolve(id).resolve("transcript.jsonl");
        String text = Files.readString(transcript);
        Files.writeString(transcript, text.replace("Let me look around.", "Let me sleep."));
        assertNotEquals(text, Files.readString(transcript));
        try (AgentSession session = open(id)) {
            TurnResult result = session.runTurn("#hello", new CancelToken());
            assertTrue(result.text().contains("bound to a different conversation"), result.text());
        }
    }

    @Test
    void aSlowAnswerCanBeStoppedAndTheConversationGoesOn() throws Exception {
        try (AgentSession session = open(null)) {
            var cancel = new CancelToken();
            Thread.ofVirtual().start(() -> {
                while (events.stream().noneMatch(AgentEvent.TextDelta.class::isInstance)) Thread.onSpinWait();
                cancel.cancel();
            });
            assertEquals(TurnEnd.CANCELLED, session.runTurn("#slow", cancel).end());
            assertEquals(TurnEnd.COMPLETED, session.runTurn("#hello", new CancelToken()).end());
        }
    }

    @Test
    void aFailureComesBackWhenYouTryTheScenarioAgain() throws Exception {
        for (int i = 0; i < 2; i++) {
            try (AgentSession session = open(null)) {
                assertTrue(session.runTurn("#overloaded", new CancelToken()).text().contains("attempt 3"));
            }
        }
    }
}
