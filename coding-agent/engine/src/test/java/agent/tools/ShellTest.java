package agent.tools;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The programs in these tests write to a file as long as they live. If the file stops growing, they are dead. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ShellTest {

    private static final Duration LONG = Duration.ofSeconds(30);
    private static final String HEARTBEAT = "while true; do echo x >> beat.txt; sleep 0.1; done";

    @TempDir Path temp;
    private Shell shell;

    @BeforeEach
    void setUp() {
        Optional<Path> bash = Shell.findBash();
        assumeTrue(bash.isPresent(), "no bash here");
        shell = new Shell(bash.get());
    }

    private void assertNothingRunsAnymore() throws Exception {
        Path beat = temp.resolve("beat.txt");
        assertTrue(Files.size(beat) > 0, "it never ran, so this test would prove nothing");
        long before = Files.size(beat);
        Thread.sleep(1_500);
        assertEquals(before, Files.size(beat), "something is still running");
    }

    @Test
    void returnsOutputErrorsAndExitCodeAndKeepsQuotes() throws Exception {
        var result = shell.run("echo \"a \\\"b\\\"\" 'c d' \u00fc; echo problem >&2; exit 3", temp, LONG);
        assertEquals(new Shell.Result("a \"b\" c d \u00fc\nproblem", 3, false), result);
    }

    @Test
    void startsInTheFolderWithEmptyInputAndWithoutTheApiKey() throws Exception {
        Files.writeString(temp.resolve("here.txt"), "");
        assertNotNull(System.getenv("ANTHROPIC_API_KEY"), "the build sets one, so there is something to leak");
        var result = shell.run("ls; read line; echo \"read:$line\"; env | grep -c ANTHROPIC_", temp, LONG);
        assertEquals("here.txt\nread:\n0", result.output());
    }

    @Test
    void keepsTheStartAndTheEndOfLongOutput() throws Exception {
        String output = shell.run("seq 1 100000", temp, LONG).output();
        assertTrue(output.length() < 26_000, "length " + output.length());
        assertTrue(output.startsWith("1\n2\n") && output.endsWith("99999\n100000"), "start and end must be there");
        assertTrue(output.contains("bytes left out"));
    }

    @Test
    void theTimeLimitStopsNestedProcesses() throws Exception {
        var result = shell.run("echo start; bash -c 'bash -c \"" + HEARTBEAT + "\"; :'", temp, Duration.ofSeconds(4));
        assertTrue(result.timedOut());
        assertEquals("start", result.output());
        assertNothingRunsAnymore();
    }

    @Test
    void nothingStaysInTheBackground() throws Exception {
        var result = shell.run("(" + HEARTBEAT + ") & sleep 1; echo done", temp, LONG);
        assertEquals(new Shell.Result("done", 0, false), result);
        assertNothingRunsAnymore();
    }

    @Test
    void theTimeLimitStopsWindowsProgramsStartedByWindowsPrograms() throws Exception {
        assumeTrue(File.separatorChar == '\\', "only on Windows");
        Files.writeString(temp.resolve("outer.bat"), "@cmd /c .\\inner.bat\r\n");
        Files.writeString(temp.resolve("inner.bat"),
                "@echo off\r\n:again\r\necho x>>beat.txt\r\nping -n 2 127.0.0.1 >nul\r\ngoto again\r\n");
        var result = shell.run("cmd //c '.\\outer.bat'", temp, Duration.ofSeconds(4));
        assertTrue(result.timedOut(), result.toString());
        assertNothingRunsAnymore();
    }

    @Test
    void aCancelStopsEverythingEvenIfItComesTwice() throws Exception {
        Thread runner = Thread.ofPlatform().start(() -> {
            try {
                shell.run(HEARTBEAT, temp, LONG);
            } catch (IOException | InterruptedException e) {
                // expected
            }
        });
        while (!Files.exists(temp.resolve("beat.txt"))) Thread.sleep(50);
        runner.interrupt();
        Thread.sleep(50);
        runner.interrupt();
        runner.join(10_000);
        assertFalse(runner.isAlive());
        assertNothingRunsAnymore();
    }
}
