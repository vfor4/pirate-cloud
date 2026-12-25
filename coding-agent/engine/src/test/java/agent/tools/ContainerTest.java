package agent.tools;

import static org.junit.jupiter.api.Assertions.*;

import agent.testing.Docker;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** What a command can do in there. Uses real Docker, and is skipped without it. */
@Timeout(value = 90, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ContainerTest {

    private static final Duration LONG = Duration.ofSeconds(60);

    @TempDir Path temp;
    private Path work;
    private Container container;

    @BeforeEach
    void setUp() throws Exception {
        Docker.assumeRunning();
        work = Files.createDirectories(temp.resolve("work"));
        container = new Container(Docker.program(), Docker.SETTINGS, "coding-agent-test=" + temp.getFileName(), work,
                temp.resolve("scratch"));
    }

    private String run(String command) throws Exception {
        return container.run(command, work, LONG).output();
    }

    @Test
    void returnsOutputErrorsAndExitCodeAndKeepsQuotes() throws Exception {
        var result = container.run("echo \"a \\\"b\\\"\" 'c d' \u00fc; echo problem >&2; exit 3", work, LONG);
        assertEquals(new CommandRunner.Result("a \"b\" c d \u00fc\nproblem", 3, false), result);
    }

    @Test
    void keepsTheOrderOfOutputAndErrors() throws Exception {
        assertEquals("1\n2\n3\n4", run("echo 1; echo 2 >&2; echo 3; echo 4 >&2"));
    }

    @Test
    void seesOnlyTheWorkspace() throws Exception {
        Files.writeString(temp.resolve("outside.txt"), "outside");
        Files.writeString(work.resolve("inside.txt"), "inside");
        assertEquals("inside", run("cat inside.txt; echo new > new.txt; ls ../ | grep outside"));
        assertEquals("new", Files.readString(work.resolve("new.txt")).strip());
        assertEquals("", run("find / -name outside.txt 2>/dev/null; ls -A /mnt"));
    }

    @Test
    void hasNoNetwork() throws Exception {
        String output = run("""
                for target in 1.1.1.1/443 host.docker.internal/80 192.168.65.254/80 172.17.0.1/80; do
                  timeout 5 bash -c "echo > /dev/tcp/$target" 2>/dev/null && echo "REACHED $target"
                done
                ls /sys/class/net""");
        assertEquals("lo", output, "only the loopback device may exist");
    }

    @Test
    void hasNoSecretsAndNoRights() throws Exception {
        assertNotNull(System.getenv("ANTHROPIC_API_KEY"), "the build sets one, so there is something to leak");
        String output = run("""
                env | grep -i -E 'anthropic|test-key'
                ls /var/run/docker.sock 2>/dev/null
                id -u; grep CapEff /proc/self/status; grep NoNewPrivs /proc/self/status""");
        assertFalse(output.contains("ANTHROPIC") || output.contains("test-key") || output.contains("docker.sock"), output);
        assertFalse(output.startsWith("0\n"), "it must not be root");
        assertTrue(output.contains("CapEff:\t0000000000000000") && output.contains("NoNewPrivs:\t1"), output);
    }

    @Test
    void cannotTouchGit() throws Exception {
        Files.writeString(work.resolve(".git"), "gitdir: C:/real");
        run("rm -rf .git; mv .git other; echo 'gitdir: /work/evil' > .git; umount .git");
        assertEquals("gitdir: C:/real", Files.readString(work.resolve(".git")));
        assertEquals("", run("cat .git"), "not even where the real one is");
    }

    @Test
    void cannotUseMoreMemoryThanAllowed() throws Exception {
        // Fills shared memory and a shell variable. Without the limit, both would work on nearly every computer.
        var result = container.run("x=$(head -c 900M /dev/zero | tr '\\0' x); echo ${#x}", work, LONG);
        assertNotEquals(0, result.exitCode());
        assertFalse(result.output().contains("943718400"), result.output());
    }

    @Test
    void theTimeLimitStopsEverything() throws Exception {
        var result = container.run("(while true; do echo x >> beat.txt; sleep 0.1; done) & sleep 60", work,
                Duration.ofSeconds(5));
        assertTrue(result.timedOut());
        Path beat = work.resolve("beat.txt");
        long before = Files.size(beat);
        assertTrue(before > 0, "it never ran, so this test would prove nothing");
        Thread.sleep(1_500);
        assertEquals(before, Files.size(beat), "something is still running");
    }

    @Test
    void aCancelStopsEverything() throws Exception {
        Path beat = work.resolve("beat.txt");
        Thread turn = Thread.ofPlatform().start(() -> {
            try {
                container.run("while true; do echo x >> beat.txt; sleep 0.1; done", work, LONG);
            } catch (Exception e) {
                // interrupted
            }
        });
        while (!Files.exists(beat)) Thread.sleep(100);
        turn.interrupt();
        turn.join();
        long before = Files.size(beat);
        Thread.sleep(1_500);
        assertEquals(before, Files.size(beat), "something is still running");
    }

    @Test
    void theHomeFolderStaysForTheNextCommand() throws Exception {
        run("echo cached > ~/x");
        assertEquals("cached /home/agent", run("echo $(cat ~/x) $HOME"));
    }

    @Test
    void saysWhatIsMissing() throws Exception {
        assertNull(Container.problem(Docker.program(), Docker.SETTINGS.image()));
        assertTrue(Container.problem(null, "x").contains("not installed"));
        assertTrue(Container.problem(Docker.program(), "no-such-image").contains("docker pull no-such-image"));
    }
}
