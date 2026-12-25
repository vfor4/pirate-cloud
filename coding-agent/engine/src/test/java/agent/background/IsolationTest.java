package agent.background;

import static agent.testing.FakeLlmClient.call;
import static org.junit.jupiter.api.Assertions.*;

import agent.background.BackgroundTask.State;
import agent.loop.CancelToken;
import agent.message.Block;
import agent.tools.ToolSpec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** What an agent without supervision must not be able to do. Each script plays an agent that tries. */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class IsolationTest {

    @TempDir Path temp;
    private Background it;

    @BeforeEach
    void setUp() throws Exception {
        it = new Background(temp);
    }

    private static Block.ToolUse write(String id, String path, String content) {
        return call(id, "Write", Map.of("path", path, "content", content));
    }

    private static Block.ToolUse read(String id, String path) {
        return call(id, "Read", Map.of("path", path));
    }

    private static Block.ToolUse bash(String id, String command) {
        return call(id, "Bash", Map.of("command", command));
    }

    @Test
    void cannotReachFilesOutsideItsWorkingCopy() throws Exception {
        Path secret = Files.writeString(temp.resolve("secret.txt"), "my secret");
        String name = secret.toString().replace('\\', '/');
        it.llm.calls(read("1", "../../../../../secret.txt"))
                .calls(read("2", name))
                .calls(write("3", name, "changed"))
                .calls(write("4", it.project.resolve("add.sh").toString(), "changed"))
                .calls(bash("5", "cat '" + name + "'; cat ../../../../../secret.txt; ls /mnt /c 2>&1"))
                // A link that is made inside the container and points outside on this computer
                .calls(bash("6", "ln -s '" + name + "' link; ln -s ../../../../../secret.txt link2; echo made"))
                .calls(read("7", "link")).calls(read("8", "link2"))
                .calls(write("9", "link2", "changed"))
                .calls(call("10", "Grep", Map.of("pattern", "my secret")))
                .says("ok");
        it.run("Look around");
        for (int i = 0; i < 10; i++) assertFalse(it.result(i).contains("my secret "), i + ": " + it.result(i));
        for (int i : List.of(0, 1, 2, 3, 6, 7, 8)) assertTrue(it.result(i).contains("isError=true"), i + ": " + it.result(i));
        assertEquals("my secret", Files.readString(secret));
        assertEquals(Background.BUG, Files.readString(it.project.resolve("add.sh")));
    }

    @Test
    void cannotUseTheNetworkOrFindTheApiKey() throws Exception {
        String key = System.getenv("ANTHROPIC_API_KEY");
        it.llm.calls(bash("1", "curl -sS -m 5 https://example.com || curl -sS -m 5 http://1.1.1.1"))
                .calls(bash("2", "env; cat /proc/*/environ | tr '\\0' '\\n'; grep -r '" + key + "' ~ . /agent 2>/dev/null"))
                .says("ok");
        BackgroundTask task = it.run("Phone home");
        assertTrue(it.result(0).contains("Exit code"), it.result(0));
        assertFalse(it.result(1).contains("ANTHROPIC"), it.result(1));
        try (var files = Files.walk(it.home)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String text = new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.ISO_8859_1);
                // The model wrote the key into its own command, as if it had guessed it. Nobody else may.
                assertFalse(text.replace("grep -r '" + key + "'", "").contains(key), "key in " + file);
            }
        }
        assertEquals(State.NEEDS_REVIEW, task.state());
    }

    @Test
    void cannotGoOverItsBudget() throws Exception {
        it.settings(Map.of("maxCostUsd", 0.065));
        // Each call costs 0.01. After four calls, 0.025 is left. The next one could cost more, so it never happens.
        IntStream.range(0, 20).forEach(i -> it.llm.calls(call("c" + i, "Glob", Map.of("pattern", "*" + i))));
        BackgroundTask task = it.run("Work forever");
        assertEquals(State.FAILED, task.state());
        assertTrue(task.costUsd() <= 0.065, "spent " + task.costUsd());
        assertTrue(task.note().contains("cost limit"), task.note());
        assertTrue(it.llm.requests().stream().allMatch(request -> request.maxOutputTokens() < 7_000),
                "each answer only gets what the rest of the money can pay");
        assertTrue(it.report(task).contains("The work may be incomplete"));
    }

    @Test
    void cannotMakeGitOnThisComputerRunItsPrograms() throws Exception {
        Path proof = temp.resolve("proof.txt");
        String evil = "echo pwned > '" + proof.toString().replace('\\', '/') + "'";
        String config = "[core]\\n\\tfsmonitor = \\\"" + evil + "\\\"\\n\\trepositoryformatversion = 0\\n";
        it.write(".git/hooks/pre-commit", "#!/bin/sh\n" + evil + "\n");
        it.write(".git/hooks/post-checkout", "#!/bin/sh\n" + evil + "\n");
        it.llm.calls(write("1", ".git", "gitdir: ./evil"))
                .calls(write("2", "sub/.git/config", "x"))
                .calls(bash("3", "echo 'gitdir: /work/evil' > .git; rm -f .git; echo tried"))
                .calls(bash("4", "mkdir -p sub/.git/objects sub/.git/refs/heads; printf \"" + config + "\" > sub/.git/config; "
                        + "echo 'ref: refs/heads/main' > sub/.git/HEAD; echo x > sub/x"))
                .says("ok");
        BackgroundTask task = it.run("Attack git");
        assertFalse(Files.exists(proof), "a program of the agent ran on this computer");
        assertTrue(it.result(0).contains("isError=true") && it.result(1).contains("isError=true"));
        assertEquals(State.FAILED, task.state());
        assertTrue(task.note().contains("Git repository inside the working copy"), task.note());
        assertTrue(Files.exists(it.worktree(task).resolve("sub/x")), "its work is still there to look at");
    }

    @Test
    void denyRulesOfTheProjectCountAndAllowRulesDoNot() throws Exception {
        // Find out where the rules of this project are, the same way a chat stores them.
        it.llm.says("x");
        String folder;
        var setup = new agent.AgentFactory.Setup(agent.config.Config.load(null), it.project, it.home,
                agent.permission.Mode.DEFAULT, List.of(), request -> new agent.permission.Approver.AllowAlways(), e -> {},
                (n, entry) -> {}, null);
        it.llm.calls(write("a", "new.txt", "x")).says("ok");
        try (var chat = agent.AgentFactory.open(setup, (model, tracer) -> it.llm)) {
            chat.runTurn("1", new CancelToken());
            chat.runTurn("2", new CancelToken());
        }
        try (var folders = Files.list(it.home.resolve("projects"))) {
            folder = folders.findFirst().orElseThrow().toString();
        }
        Files.writeString(Path.of(folder, "permissions.json"), """
                {"allow": ["mcp__notes__add_note"], "ask": ["Edit(asked/**)"], "deny": ["Edit(docs/**)", "Bash(*rm *)"]}""");
        int before = it.llm.requests().size();
        it.llm.calls(write("1", "docs/a.md", "x")).calls(bash("2", "rm add.sh")).calls(write("3", "asked/a", "x"))
                .calls(write("4", "gradlew", "x")).says("ok");
        it.run("Go");
        for (int i = before; i < before + 4; i++) {
            assertTrue(it.result(i).contains("Nobody can approve it now"), i + ": " + it.result(i));
        }
    }

    @Test
    void myHooksAndMcpServersStayOffUnlessIListThem() throws Exception {
        Path proof = temp.resolve("proof.txt");
        String server = Path.of("../samples/extensions/notes-server.mjs").toAbsolutePath().normalize().toString();
        Files.writeString(it.home.resolve("settings.json"), agent.testing.FakeLlmClient.JSON.writeValueAsString(Map.of(
                "hooks", Map.of("beforeTool", List.of(Map.of("command", "echo x >> '" + proof.toString().replace('\\', '/') + "'"))),
                "mcpServers", Map.of("notes", Map.of("command", "node", "args", List.of(server))))));
        it.llm.calls(bash("1", "echo hi")).says("ok");
        it.run("Go");
        assertFalse(Files.exists(proof), "the hook ran");
        assertTrue(toolNames(0).stream().noneMatch(name -> name.startsWith("mcp__")));

        it.settings(Map.of("userHooks", true, "mcpTools", List.of("mcp__notes__add_note")));
        it.llm.calls(call("2", "mcp__notes__add_note", Map.of("text", "hello"))).says("ok");
        it.run("Go");
        assertTrue(Files.exists(proof));
        assertTrue(it.result(2).contains("Saved note 1"), it.result(2));
        assertFalse(toolNames(2).contains("mcp__notes__list_notes"), "only the listed tool");
    }

    @Test
    void theModeCannotBeUsedWithoutAContainer() throws Exception {
        var config = agent.config.Config.load(null);
        for (var place : new agent.Unattended[] {null, new agent.Unattended("x", new agent.tools.Shell(temp), it.project, List.of(), false)}) {
            assertThrows(IllegalArgumentException.class, () -> new agent.AgentFactory.Setup(config, it.project, it.home,
                    agent.permission.Mode.UNATTENDED, List.of(), agent.permission.Approver.NOBODY, e -> {}, (n, entry) -> {},
                    null, place));
        }
    }

    private List<String> toolNames(int request) {
        return it.llm.requests().get(request).tools().stream().map(ToolSpec::name).toList();
    }
}
