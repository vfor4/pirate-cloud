package agent.background;

import static agent.testing.FakeApi.*;
import static org.junit.jupiter.api.Assertions.*;

import agent.background.BackgroundTask.State;
import agent.testing.FakeApi;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Real programs, one of them killed in the middle of its work. Only the API is fake. */
@Timeout(value = 150, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RestartTest {

    @TempDir Path temp;
    private final List<Process> programs = new ArrayList<>();
    private FakeApi api;

    private Process agent(Path userHome, String... arguments) throws IOException {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Duser.home=" + userHome,
                "-cp", System.getProperty("java.class.path"), "agent.Main"));
        command.addAll(List.of(arguments));
        var builder = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(temp.resolve("log" + programs.size() + ".txt").toFile());
        builder.environment().put("ANTHROPIC_API_KEY", "test-key-123456");
        builder.environment().put("ANTHROPIC_BASE_URL", api.url());
        Process program = builder.start();
        programs.add(program);
        return program;
    }

    @AfterEach
    void stop() throws Exception {
        for (Process program : programs) {
            program.destroyForcibly().waitFor();
        }
        api.close();
    }

    @Test
    void aKilledProgramNeverLeadsToASecondRun() throws Exception {
        api = new FakeApi();
        var it = new Background(temp);
        // For the real program, the agent's own folder is in the home of the user.
        Path userHome = Files.createDirectories(temp.resolve("user"));
        Path home = Files.createDirectories(userHome.resolve(".coding-agent"));
        Files.copy(it.home.resolve("background.json"), home.resolve("background.json"));
        var store = new TaskStore(home);

        Process add = agent(userHome, "--workspace", it.project.toString(), "--background", "Write a file");
        assertEquals(0, add.waitFor());
        BackgroundTask task = store.list().getFirst();

        api.streams(stream(START, toolUse(0, "1", "Write", Map.of("path", "new.txt", "content", "first run")),
                end("tool_use"), STOP));
        api.hangsAfter(START);
        Process first = agent(userHome, "--run-tasks");
        assertTrue(api.hanging.await(60, TimeUnit.SECONDS), () -> log(1));

        api.streams(answer("Done."));
        agent(userHome, "--run-tasks"); // a second one, while the first one is still alive
        Thread.sleep(4_000);
        assertEquals(2, api.requests.size(), "it must not touch the task");
        assertEquals(1, store.load(task.id()).starts());

        first.destroyForcibly().waitFor(); // no chance to clean up
        while (!store.load(task.id()).isOver()) Thread.sleep(100);

        BackgroundTask result = store.load(task.id());
        assertEquals(State.NEEDS_REVIEW, result.state(), () -> result.note() + log(2));
        assertEquals(2, result.starts());
        assertEquals(3, api.requests.size());
        String resumed = api.requests.getLast().path("messages").toString();
        assertTrue(resumed.contains("first run") && resumed.contains("the program was restarted"), resumed);
        assertEquals("first run", it.git("show", "agent/" + task.id() + ":new.txt"));
        assertEquals(1, it.git("branch", "--list", "agent/*").lines().count());

        Process list = agent(userHome, "--tasks");
        assertEquals(0, list.waitFor());
        assertTrue(log(3).contains(task.id()) && log(3).contains("needs review"), log(3));
    }

    private String log(int program) {
        try {
            return "\n" + Files.readString(temp.resolve("log" + program + ".txt"));
        } catch (IOException e) {
            return e.toString();
        }
    }
}
