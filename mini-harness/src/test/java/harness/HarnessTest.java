package harness;

import static org.junit.jupiter.api.Assertions.*;

import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** Runs the real harness and SDK against a scripted fake API on localhost: no key, no cost. */
class HarnessTest {
    static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path root;
    HttpServer server;
    Llm llm;
    final Queue<String> replies = new ConcurrentLinkedQueue<>();
    final List<JsonNode> requests = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.add(JSON.readTree(exchange.getRequestBody()));
            String reply = replies.poll();
            byte[] body = (reply == null ? "{}" : reply).getBytes();
            exchange.getResponseHeaders().add("content-type", "application/json");
            exchange.sendResponseHeaders(reply == null ? 400 : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        llm = new Llm(AnthropicOkHttpClient.builder().apiKey("test")
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort()).build(), "fake-model");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    // ---- scripting helpers ----

    void reply(String stop, long inputTokens, Object... blocks) throws Exception {
        var message = new LinkedHashMap<String, Object>();
        message.putAll(Map.of("id", "msg_1", "type", "message", "role", "assistant", "model", "fake-model",
                "content", List.of(blocks), "stop_reason", stop,
                "usage", Map.of("input_tokens", inputTokens, "output_tokens", 1)));
        message.put("stop_sequence", null);
        replies.add(JSON.writeValueAsString(message));
    }

    void says(String text) throws Exception {
        reply("end_turn", 10, Map.of("type", "text", "text", text));
    }

    static Map<String, Object> call(String id, String tool, Map<String, String> input) {
        return Map.of("type", "tool_use", "id", id, "name", tool, "input", input);
    }

    Agent agent(boolean approve) {
        return Main.newAgent(llm, root, (tool, details) -> approve);
    }

    /** The tool_result blocks in the last message of a request. */
    JsonNode results(int request) {
        JsonNode messages = requests.get(request).get("messages");
        return messages.get(messages.size() - 1).get("content");
    }

    // ---- agent loop ----

    @Test
    void readsThenEditsThenFinishes() throws Exception {
        Files.writeString(root.resolve("a.txt"), "one two");
        reply("tool_use", 10, call("t1", "read_file", Map.of("path", "a.txt")));
        reply("tool_use", 10, call("t2", "edit_file", Map.of("path", "a.txt", "old_text", "two", "new_text", "2")));
        says("done");

        assertEquals("done", agent(true).run("change it"));
        assertEquals("one 2", Files.readString(root.resolve("a.txt")));
        assertEquals("t1", results(1).get(0).get("tool_use_id").asText());
        assertEquals("one two", results(1).get(0).get("content").asText());
        // The history is append-only, which is what makes prompt caching work.
        JsonNode earlier = requests.get(1).get("messages"), later = requests.get(2).get("messages");
        for (int i = 0; i < earlier.size(); i++) assertEquals(earlier.get(i), later.get(i));
        assertEquals("ephemeral", requests.get(0).get("cache_control").get("type").asText());
    }

    @Test
    void returnsAllResultsInOneMessageAndRespectsDenial() throws Exception {
        reply("tool_use", 10, call("t1", "write_file", Map.of("path", "x", "content", "x")),
                call("t2", "list_files", Map.of("path", ".")));
        says("ok");
        agent(false).run("go");
        assertEquals(2, results(1).size());
        assertTrue(results(1).get(0).get("is_error").asBoolean());
        assertFalse(results(1).get(1).get("is_error").asBoolean());
        assertFalse(Files.exists(root.resolve("x")));
    }

    @Test
    void doesNotRunToolCallsFromCutOffReply() throws Exception {
        reply("max_tokens", 10, call("t1", "write_file", Map.of("path", "x", "content", "x")));
        says("ok");
        agent(true).run("go");
        assertFalse(Files.exists(root.resolve("x")));
        assertTrue(results(1).get(0).get("is_error").asBoolean());
    }

    @Test
    void stopsAtTheStepLimit() throws Exception {
        for (int i = 0; i < Agent.MAX_STEPS + 5; i++) reply("tool_use", 10, call("t" + i, "list_files", Map.of("path", ".")));
        assertTrue(agent(true).run("loop").startsWith("[Stopped after"));
        assertEquals(Agent.MAX_STEPS, requests.size());
    }

    @Test
    void compactsLongHistory() throws Exception {
        reply("tool_use", 200_000, call("t1", "list_files", Map.of("path", ".")));
        says("THE SUMMARY");
        says("finished");
        assertEquals("finished", agent(true).run("big job"));
        assertEquals("none", requests.get(1).get("tool_choice").get("type").asText());
        assertEquals(1, requests.get(2).get("messages").size());
        assertTrue(requests.get(2).get("messages").toString().contains("THE SUMMARY"));
    }

    @Test
    void subagentHasFreshContextAndReadOnlyTools() throws Exception {
        reply("tool_use", 10, call("t1", "delegate", Map.of("task", "look around")));
        says("sub result");
        says("main result");
        assertEquals("main result", agent(true).run("SECRET REQUEST"));
        assertEquals(2, requests.get(1).get("tools").size());
        assertFalse(requests.get(1).get("messages").toString().contains("SECRET REQUEST"));
        assertEquals("sub result", results(2).get(0).get("content").asText());
    }

    // ---- tools and prompt ----

    Tools.Result run(Tools tools, String name, Map<String, String> input) {
        return tools.run(name, com.anthropic.core.JsonValue.from(input));
    }

    @Test
    void fileToolsStayInsideTheWorkspace(@TempDir Path outside) throws Exception {
        Files.writeString(outside.resolve("secret"), "s");
        Files.createSymbolicLink(root.resolve("link"), outside);
        Tools tools = Tools.full(root, (t, d) -> true, task -> "");
        for (String path : List.of("../x", outside.resolve("secret").toString(), "link/secret")) {
            assertTrue(run(tools, "read_file", Map.of("path", path)).text().contains("outside the workspace"), path);
        }
        assertTrue(run(tools, "write_file", Map.of("path", "link/new", "content", "x")).isError());
        assertFalse(Files.exists(outside.resolve("new")));
    }

    @Test
    void refusesToEditStaleFile() throws Exception {
        Path file = Files.writeString(root.resolve("a"), "v1");
        Tools tools = Tools.full(root, (t, d) -> true, task -> "");
        var edit = Map.of("path", "a", "old_text", "v", "new_text", "w");
        assertTrue(run(tools, "edit_file", edit).isError());
        run(tools, "read_file", Map.of("path", "a"));
        Files.writeString(file, "v2");
        assertTrue(run(tools, "edit_file", edit).isError());
        run(tools, "read_file", Map.of("path", "a"));
        assertFalse(run(tools, "edit_file", edit).isError());
        assertEquals("w2", Files.readString(file));
    }

    @Test
    void commandsReportExitCodeAndLongOutputIsTruncated() throws Exception {
        Tools tools = Tools.full(root, (t, d) -> true, task -> "");
        assertEquals("exit code 3\nhi\n", run(tools, "run_command", Map.of("command", "echo hi; exit 3")).text());
        String big = run(tools, "run_command", Map.of("command", "seq 1 20000; echo END")).text();
        assertTrue(big.length() < Tools.MAX_OUTPUT_CHARS + 200 && big.endsWith("END\n"));
    }

    @Test
    void memoryAndSkillsReachTheNextSystemPrompt() throws Exception {
        Path skill = Files.createDirectories(root.resolve(".harness/skills/demo")).resolve("SKILL.md");
        Files.writeString(skill, "---\ndescription: demo skill\n---\nFULL BODY");
        run(Tools.full(root, (t, d) -> true, task -> ""), "remember", Map.of("fact", "likes tabs"));
        String prompt = Prompt.build(root);
        assertTrue(prompt.contains("- likes tabs") && prompt.contains("SKILL.md: demo skill"));
        assertFalse(prompt.contains("FULL BODY"));
    }

    // ---- workflows ----

    @Test
    void workflowsFollowTheirPattern() throws Exception {
        var flows = new Workflows(llm);
        says("- a\n- b\n- c"); says("article");
        assertEquals("article", flows.run("chain", "x"));
        says("no bullets");
        assertThrows(IllegalStateException.class, () -> flows.run("chain", "x"));
        says("math"); says("42");
        assertEquals("42", flows.run("route", "x"));
        assertTrue(requests.getLast().get("system").asText().contains("math tutor"));
        says("r"); says("r"); says("r");
        assertTrue(flows.run("parallel", "x").contains("## security\nr"));
        says("yes"); says("no"); says("Yes.");
        assertTrue(flows.run("vote", "x").startsWith("yes"));
        says("one\ntwo"); says("p"); says("p"); says("combined");
        assertEquals("combined", flows.run("orchestrate", "x"));
        says("draft"); says("too long"); says("better"); says("PASS");
        assertEquals("better", flows.run("evaluate", "x"));
        assertTrue(replies.isEmpty());
    }

    @Test
    void longRunningUsesFreshSessionsUntilAllFeaturesPass() throws Exception {
        String f = LongRunning.FEATURES;
        reply("tool_use", 10, call("t1", "write_file", Map.of("path", f, "content", "[{\"passes\": false}]")));
        says("planned");
        reply("tool_use", 10, call("t2", "read_file", Map.of("path", f)));
        reply("tool_use", 10, call("t3", "edit_file", Map.of("path", f, "old_text", "false", "new_text", "true")));
        says("built");
        assertEquals("All features pass.", LongRunning.run(root, "goal", 3, () -> agent(true)));
        assertEquals(1, requests.get(2).get("messages").size());
    }
}
