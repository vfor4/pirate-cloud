package agent;

import static agent.testing.FakeApi.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import agent.testing.FakeApi;
import agent.tools.Shell;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Starts the real program as its own process. Only the API is fake. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class MainTest {

    @TempDir Path temp;
    private Path project;
    private FakeApi api;

    private record Output(int exitCode, String out, String err) {}

    @BeforeEach
    void setUp() throws IOException {
        api = new FakeApi();
        project = Files.createDirectories(temp.resolve("project"));
        Files.writeString(project.resolve("Account.java"), "class Account {}\n// key test-key-123456\n");
    }

    @AfterEach
    void stop() {
        api.close();
    }

    private Process start(String apiKey, String... args) throws IOException {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Duser.home=" + temp, "-cp", System.getProperty("java.class.path"),
                "agent.Main", "--workspace", project.toString()));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command);
        builder.environment().keySet().removeIf(name -> name.startsWith("ANTHROPIC_"));
        // Points the SDK away from a login that may exist on this computer.
        builder.environment().put("ANTHROPIC_CONFIG_DIR", temp.resolve("no-login").toString());
        if (apiKey != null) builder.environment().put("ANTHROPIC_API_KEY", apiKey);
        builder.environment().put("ANTHROPIC_BASE_URL", api.url());
        // The sample project needs java and javac.
        String pathName = builder.environment().keySet().stream()
                .filter(name -> name.equalsIgnoreCase("PATH")).findFirst().orElse("PATH");
        builder.environment().merge(pathName, Path.of(System.getProperty("java.home"), "bin").toString(),
                (old, java) -> java + File.pathSeparator + old);
        return builder.start();
    }

    /** Reads the output in the background, so that a test can wait for a question before it answers. */
    private static final class Conversation {
        private final Process process;
        private final StringBuffer out = new StringBuffer();
        private final StringBuffer err = new StringBuffer();
        private int position;

        Conversation(Process process) {
            this.process = process;
            collect(process.getInputStream(), out);
            collect(process.getErrorStream(), err);
        }

        private static void collect(InputStream stream, StringBuffer target) {
            Thread.ofPlatform().daemon().start(() -> {
                try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                    for (int c; (c = reader.read()) >= 0; ) target.append((char) c);
                } catch (IOException ignored) {
                    // the process ended
                }
            });
        }

        /** Waits for text that comes after everything we waited for before. Returns what was printed until then. */
        String waitFor(String text) throws InterruptedException {
            for (int i = 0; i < 400; i++) {
                int at = out.indexOf(text, position);
                if (at >= 0) {
                    String seen = out.substring(position, at);
                    position = at + text.length();
                    return seen;
                }
                Thread.sleep(50);
            }
            return fail("'" + text + "' did not come. Output:\n" + out + "\nErrors:\n" + err);
        }

        void type(String line) throws IOException {
            process.getOutputStream().write((line + "\n").getBytes(StandardCharsets.UTF_8));
            process.getOutputStream().flush();
        }
    }

    private static Output finish(Process process, String input) throws Exception {
        var err = CompletableFuture.supplyAsync(() -> readAll(process.getErrorStream()));
        try (var in = process.getOutputStream()) {
            in.write(input.getBytes(StandardCharsets.UTF_8));
        }
        String out = readAll(process.getInputStream());
        assertTrue(process.waitFor(20, TimeUnit.SECONDS));
        return new Output(process.exitValue(), out, err.join());
    }

    private static String readAll(InputStream stream) {
        try {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r", "");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void oneShotReadsAFileAndPrintsOnlyTheAnswer() throws Exception {
        api.streams(stream(START, text(0, "Let me look."), toolUse(1, "c1", "Read", Map.of("path", "Account.java")),
                end("tool_use"), STOP)).streams(answer("Gr\u00fc\u00dfe: Account.java:1\u001b[2J"));
        Output output = finish(start("test-key-123456", "-p", "What is in Account.java?"), "");
        assertEquals(0, output.exitCode(), output.err());
        assertEquals("Gr\u00fc\u00dfe: Account.java:1[2J\n", output.out());
        assertTrue(output.err().contains("> Read"), output.err());

        String result = api.requests.get(1).at("/messages/3/content/0/content").asText();
        assertEquals("     1\tclass Account {}\n     2\t// key [REDACTED]\n", result);
        checkTrace();
    }

    private void checkTrace() throws IOException {
        Path file;
        try (var files = Files.list(temp.resolve(".coding-agent/traces"))) {
            file = files.findFirst().orElseThrow();
        }
        String text = Files.readString(file);
        assertFalse(text.contains("test-key-123456"), "the key must never be in the trace");
        List<String> types = new ArrayList<>();
        for (String line : text.lines().toList()) {
            JsonNode entry = new ObjectMapper().readTree(line);
            types.add(entry.path("type").asText());
        }
        assertEquals(List.of("model_call", "tool_call", "model_call"), types);
    }

    @Test
    void oneShotFailsWithAnExitCode() throws Exception {
        api.fails(400, "invalid_request_error", "bad idea");
        Output output = finish(start("test-key-123456", "-p", "Hi"), "");
        assertEquals(1, output.exitCode());
        assertEquals("", output.out());
        assertTrue(output.err().contains("bad idea"), output.err());
    }

    @Test
    void chatRemembersTheConversation() throws Exception {
        api.fails(529, "overloaded_error", "Busy").streams(answer("First answer.")).streams(answer("Second answer."));
        Output output = finish(start("test-key-123456"), "one\ntwo\n/exit\n");
        assertEquals(0, output.exitCode(), output.err());
        assertTrue(output.out().contains("First answer.") && output.out().contains("Second answer."), output.out());
        assertTrue(output.err().contains("Busy. Trying again"), output.err());
        assertFalse(output.err().contains("Ignore the unfinished text"), "no text was shown yet");
        assertEquals(4, api.requests.get(2).path("messages").size(), "request, reminder, answer, request");
    }

    @Test
    void anEmptyLineStopsTheAnswerAndTheChatGoesOn() throws Exception {
        api.hangsAfter(stream(START, text(0, "This will take"))).streams(answer("Still here."));
        Process process = start("test-key-123456");
        var err = CompletableFuture.supplyAsync(() -> readAll(process.getErrorStream()));
        try (var in = process.outputWriter(StandardCharsets.UTF_8);
                BufferedReader out = process.inputReader(StandardCharsets.UTF_8)) {
            in.write("go\n");
            in.flush();
            assertTrue(api.hanging.await(20, TimeUnit.SECONDS));
            Thread.sleep(500);
            in.write("\n");
            in.flush();
            assertTrue(api.disconnected.await(10, TimeUnit.SECONDS), "the request should be aborted");
            in.write("are you there?\n/exit\n");
            in.flush();
            String text = String.join("\n", out.lines().toList());
            assertTrue(text.contains("Still here."), text + err.join());
        }
        assertTrue(api.requests.get(1).toString().contains("interrupted your answer"));
    }

    private static String[] calls(String id, String tool, Map<String, ?> input) {
        return stream(START, toolUse(0, id, tool, input), end("tool_use"), STOP);
    }

    @Test
    void fixesAFailingTestAfterAsking() throws Exception {
        assumeTrue(Shell.findBash().isPresent(), "no bash here");
        try (var files = Files.list(Path.of("../samples/price"))) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Files.copy(file, project.resolve(file.getFileName()));
            }
        }
        var test = Map.of("command", "bash test.sh");
        api.streams(calls("c1", "Bash", test))
                .streams(calls("c2", "Read", Map.of("path", "Price.java")))
                .streams(calls("c3", "Edit", Map.of("path", "Price.java",
                        "oldText", "quantity > BULK_QUANTITY", "newText", "quantity >= BULK_QUANTITY")))
                .streams(calls("c4", "Bash", test))
                .streams(answer("Fixed."));

        var chat = new Conversation(start("test-key-123456"));
        chat.waitFor("> ");
        chat.type("Fix the failing test");
        assertTrue(chat.waitFor("Allow?").contains("bash test.sh"));
        chat.waitFor("stop: ");
        chat.type("sure"); // not one of the answers, so it must ask again
        chat.waitFor("stop: ");
        chat.type("a");
        String question = chat.waitFor("Allow?");
        assertTrue(question.contains("- ") && question.contains("+         if (quantity >= BULK_QUANTITY) {"), question);
        chat.waitFor("stop: ");
        chat.type("y");
        chat.waitFor("Fixed."); // the second test run did not ask again, because of "a"

        assertTrue(resultOf(1).contains("FAILED: 10 pieces get the discount"), resultOf(1));
        assertEquals("All tests passed", resultOf(4));
        assertTrue(Files.readString(project.resolve("Price.java")).contains("quantity >= BULK_QUANTITY"));

        chat.waitFor("> ");
        chat.type("/rewind 1");
        chat.waitFor("Files restored: [Price.java]");
        assertTrue(Files.readString(project.resolve("Price.java")).contains("quantity > BULK_QUANTITY"));
        chat.type("/exit");
        assertTrue(chat.process.waitFor(10, TimeUnit.SECONDS));
    }

    private String resultOf(int request) {
        JsonNode messages = api.requests.get(request).path("messages");
        return messages.get(messages.size() - 1).at("/content/0/content").asText();
    }

    @Test
    void oneShotOnlyDoesWhatWasAllowedAtTheStart() throws Exception {
        api.streams(calls("c1", "Write", Map.of("path", "a.txt", "content", "a")))
                .streams(calls("c2", "Write", Map.of("path", "docs/b.txt", "content", "b")))
                .streams(answer("Done."));
        Output output = finish(start("test-key-123456", "--allow", "Edit(docs/**)", "-p", "Write"), "");
        assertEquals(0, output.exitCode(), output.err());
        assertFalse(Files.exists(project.resolve("a.txt")));
        assertTrue(Files.exists(project.resolve("docs/b.txt")), output.err());
        assertTrue(output.err().contains("denied"), output.err());
    }

    @Test
    void explainsWhatIsMissing() throws Exception {
        api.fails(401, "authentication_error", "x-api-key header is required");
        Output noKey = finish(start(null, "-p", "Hi"), "");
        assertEquals(1, noKey.exitCode(), noKey.err());
        assertTrue(noKey.err().contains("ANTHROPIC_API_KEY"), noKey.err());
        assertEquals(1, api.requests.size(), "a wrong key is no reason to try again");
        assertEquals(2, finish(start("k", "--wrong"), "").exitCode());
        assertEquals(2, finish(start("k", "--mode", "yolo"), "").exitCode());
    }
}
