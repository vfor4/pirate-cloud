package agent;

import static agent.testing.FakeApi.*;
import static org.junit.jupiter.api.Assertions.*;

import agent.testing.FakeApi;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.IOException;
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
        return builder.start();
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

    private static String readAll(java.io.InputStream stream) {
        try {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r", "");
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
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

        String result = api.requests.get(1).at("/messages/2/content/0/content").asText();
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
        assertEquals(3, api.requests.get(2).path("messages").size());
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

    @Test
    void explainsWhatIsMissing() throws Exception {
        api.fails(401, "authentication_error", "x-api-key header is required");
        Output noKey = finish(start(null, "-p", "Hi"), "");
        assertEquals(1, noKey.exitCode(), noKey.err());
        assertTrue(noKey.err().contains("ANTHROPIC_API_KEY"), noKey.err());
        assertEquals(1, api.requests.size(), "a wrong key is no reason to try again");
        assertEquals(2, finish(start("k", "--wrong"), "").exitCode());
    }
}
