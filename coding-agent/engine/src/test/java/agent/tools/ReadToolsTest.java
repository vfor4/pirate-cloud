package agent.tools;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import agent.loop.CancelToken;
import agent.permission.Workspace;
import agent.testing.FakeLlmClient;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Read, Glob and Grep on real files. */
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ReadToolsTest {

    /** The three ways to list files. All of them must give the same answers. */
    enum Lister { RIPGREP, GIT, WALK }

    @TempDir Path root;
    private Workspace workspace;

    @BeforeEach
    void setUp() throws Exception {
        workspace = new Workspace(root);
        write("src/Account.java", "class Account {\n  void deposit(int amount) {\n    check(amount);\n  }\n}\n");
        write("src/util/Check.java", "class Check {\n  // \"quoted\" Deposit\n}\n");
        write("README.md", "# Bank\ndeposit money\n");
        write(".env", "deposit=secret\n");
        write(".gitignore", "build/\n");
        write("build/Generated.java", "void deposit() {}\n");
    }

    private void write(String path, String text) throws IOException {
        Path file = workspace.root().resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private ProjectFiles files(Lister lister) throws Exception {
        Optional<Path> none = Optional.empty();
        switch (lister) {
            case RIPGREP -> {
                Optional<Path> rg = ProjectFiles.detect(workspace).ripgrep();
                assumeTrue(rg.isPresent(), "ripgrep is not installed. Set AGENT_RG to test it.");
                return new ProjectFiles(workspace, rg, none);
            }
            case GIT -> {
                Optional<Path> git = Processes.find("git");
                assumeTrue(git.isPresent(), "git is not installed");
                var command = List.of(git.get().toString(), "init", "-q");
                assertEquals(0, new ProcessBuilder(command).directory(root.toFile()).start().waitFor());
                return new ProjectFiles(workspace, none, git);
            }
            default -> {
                return new ProjectFiles(workspace, none, none);
            }
        }
    }

    private static ToolOutcome run(Tool tool, Map<String, ?> input) throws Exception {
        JsonNode json = FakeLlmClient.JSON.valueToTree(input);
        assertEquals(List.of(), SchemaValidator.check(tool.spec().inputSchema(), json));
        return tool.run(json, new CancelToken());
    }

    private ToolOutcome read(Map<String, ?> input) throws Exception {
        return run(new ReadTool(workspace, new ReadLog()), input);
    }

    // ---- Read ----

    @Test
    void readShowsLineNumbers() throws Exception {
        assertEquals(ToolOutcome.ok("     1\t# Bank\n     2\tdeposit money\n"), read(Map.of("path", "README.md")));
    }

    @Test
    void readShowsAPartAndSaysHowToGoOn() throws Exception {
        String text = read(Map.of("path", "src/Account.java", "offset", 2, "limit", 2)).text();
        assertEquals("     2\t  void deposit(int amount) {\n     3\t    check(amount);\n"
                + "[Lines 2-3 of 5. Use offset=4 to read on.]", text);
    }

    @Test
    void readLimitsLongFilesAndLongLines() throws Exception {
        write("long.txt", ("y".repeat(200) + "\n").repeat(5_000));
        String text = read(Map.of("path", "long.txt")).text();
        assertTrue(text.length() < ReadTool.MAX_CHARS + 2_000, "length " + text.length());
        assertTrue(text.contains("of 5000. Use offset="), "must say how to go on");
        write("minified.js", "z".repeat(100_000));
        assertTrue(read(Map.of("path", "minified.js")).text().length() < 2_000);
    }

    @Test
    void readExplainsWhatIsWrong() throws Exception {
        assertTrue(read(Map.of("path", "Account.java")).text().contains("**/Account.java"));
        assertTrue(read(Map.of("path", "src")).text().contains("folder"));
        assertTrue(read(Map.of("path", "README.md", "offset", 9)).text().contains("only 2 lines"));
        Files.write(root.resolve("a.bin"), new byte[] {1, 0, 2});
        assertTrue(read(Map.of("path", "a.bin")).text().contains("binary"));
        write("empty.txt", "");
        assertEquals("(empty.txt is empty)", read(Map.of("path", "empty.txt")).text());
        assertThrows(IOException.class, () -> read(Map.of("path", ".env")));
        assertThrows(IOException.class, () -> read(Map.of("path", "../x")));
    }

    // ---- Glob ----

    @ParameterizedTest
    @EnumSource(Lister.class)
    void globFindsFilesButNotIgnoredOnes(Lister lister) throws Exception {
        var glob = new GlobTool(workspace, files(lister));
        assertEquals("src/Account.java\nsrc/util/Check.java", run(glob, Map.of("pattern", "*.java")).text());
        assertEquals("src/Account.java", run(glob, Map.of("pattern", "*.java", "path", "src/")).text().lines()
                .findFirst().orElseThrow());
        assertEquals("src/util/Check.java", run(glob, Map.of("pattern", "util/*", "path", "src")).text());
        assertTrue(run(glob, Map.of("pattern", "*.py")).text().startsWith("No files match"));
    }

    @Test
    void globSaysHowManyFilesItLeftOut() throws Exception {
        for (int i = 0; i < 250; i++) write("many/f" + i + ".txt", "");
        String text = run(new GlobTool(workspace, files(Lister.WALK)), Map.of("pattern", "many/*")).text();
        assertEquals(GlobTool.MAX_FILES + 1, text.lines().count());
        assertTrue(text.contains("200 of 250"), text.substring(text.length() - 100));
    }

    // ---- Grep ----

    @ParameterizedTest
    @EnumSource(Lister.class)
    void grepFindsLinesButNeverSecretsOrIgnoredFiles(Lister lister) throws Exception {
        var grep = new GrepTool(workspace, files(lister));
        assertEquals("README.md:2: deposit money\nsrc/Account.java:2: void deposit(int amount) {",
                run(grep, Map.of("pattern", "deposit")).text());
        assertEquals("src/Account.java:2: void deposit(int amount) {",
                run(grep, Map.of("pattern", "deposit\\(")).text());
        assertEquals("src/util/Check.java:2: // \"quoted\" Deposit",
                run(grep, Map.of("pattern", "\"quoted\" deposit", "ignoreCase", true)).text());
        assertEquals("README.md:2: deposit money", run(grep, Map.of("pattern", "deposit", "glob", "*.md")).text());
        assertEquals("src/util/Check.java:1: class Check {",
                run(grep, Map.of("pattern", "class", "path", "src", "glob", "util/*")).text());
        assertEquals("README.md:1: # Bank", run(grep, Map.of("pattern", "Bank", "path", "README.md")).text());
        assertTrue(run(grep, Map.of("pattern", "nothing-like-this")).text().startsWith("No matches"));
        assertThrows(IOException.class, () -> run(grep, Map.of("pattern", "deposit", "path", ".env")));
    }

    @ParameterizedTest
    @EnumSource(Lister.class)
    void grepExplainsABadPatternAndLimitsMatches(Lister lister) throws Exception {
        var grep = new GrepTool(workspace, files(lister));
        ToolOutcome bad = run(grep, Map.of("pattern", "deposit("));
        assertTrue(bad.isError() && bad.text().contains("not a valid regular expression"), bad.text());
        write("many.txt", "match\n".repeat(500));
        String text = run(grep, Map.of("pattern", "match")).text();
        assertEquals(GrepTool.MAX_MATCHES + 1, text.lines().count());
        assertTrue(text.contains("Only the first 100"));
    }

    @ParameterizedTest
    @EnumSource(Lister.class)
    void grepKeepsOutOfSecretFoldersButNotOutOfHarmlessOnes(Lister lister) throws Exception {
        write(".ssh/config", "needle\n");
        write("src/credentials/Login.java", "needle\n"); // a folder with this name is normal code
        var grep = new GrepTool(workspace, files(lister));
        assertEquals("src/credentials/Login.java:1: needle", run(grep, Map.of("pattern", "needle")).text());
    }

    @Test
    void aPatternThatRunsForeverCanBeStopped() throws Exception {
        write("evil.txt", "a".repeat(60) + "!");
        var grep = new GrepTool(workspace, files(Lister.WALK));
        var result = new AtomicReference<Throwable>();
        Thread search = Thread.ofPlatform().start(() -> {
            try {
                run(grep, Map.of("pattern", "(a+)+\\1b", "path", "evil.txt"));
            } catch (Throwable e) {
                result.set(e);
            }
        });
        Thread.sleep(300);
        search.interrupt();
        search.join(5_000);
        assertFalse(search.isAlive(), "the search ignored the interrupt");
        assertInstanceOf(IllegalStateException.class, result.get());
    }

    @Test
    void helperProgramsDoNotGetTheApiKey() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        // The build sets ANTHROPIC_API_KEY=test-key-of-the-build for the tests, so there is something to leak.
        assertNotNull(System.getenv("ANTHROPIC_API_KEY"));
        var result = Processes.run(List.of(java, "-cp", System.getProperty("java.class.path"),
                PrintEnvironment.class.getName()), "", root, Duration.ofSeconds(20), 1_000_000);
        assertEquals(0, result.exitCode(), result.err());
        assertTrue(result.out().toUpperCase().contains("PATH="));
        assertFalse(result.out().contains("ANTHROPIC_"), "the key leaked");
    }

    static final class PrintEnvironment {
        public static void main(String[] args) {
            System.getenv().forEach((name, value) -> System.out.println(name + "=" + value));
        }
    }
}
