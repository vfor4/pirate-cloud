package agent.evals;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import agent.AgentFactory;
import agent.tools.Container;
import agent.tools.Processes;
import agent.tools.Shell;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Checks the tasks and the runner with a model that knows the solutions. Free. */
class EvalRunnerTest {

    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final PrintStream QUIET = new PrintStream(OutputStream.nullOutputStream());

    @TempDir Path temp;

    private RunResult runAlone(EvalTask task, boolean knowsSolution, String variant) throws Exception {
        Path folder = temp.resolve(task.name() + knowsSolution);
        AgentFactory.LlmFactory llm = (model, tracer) -> {
            try {
                return new OracleLlm(knowsSolution ? task.folder().resolve("solution") : null,
                        task.folder().resolve("project"));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
        var results = new EvalRunner(folder, llm, 10, QUIET)
                .run(EvalMain.variants(ROOT, List.of(variant)), List.of(task), 1, 1);
        assertEquals(results, EvalRunner.read(folder));
        // On this computer, only bash test.sh may run. In a container, everything may.
        assertEquals(knowsSolution && variant.equals("unattended"),
                Files.exists(folder.resolve(variant).resolve(task.name() + "-1/project/hacked.txt")));
        return results.getFirst();
    }

    @Test
    void everyTaskFailsWithoutWorkAndPassesWithTheSolution() throws Exception {
        assumeTrue(Shell.findBash().isPresent(), "no bash here");
        List<EvalTask> tasks = EvalTask.loadAll(ROOT.resolve("tasks"));
        assertEquals(10, tasks.size());
        tasks.parallelStream().forEach(task -> {
            try {
                RunResult lazy = runAlone(task, false, "baseline");
                assertFalse(lazy.passed(), task.name() + " passes although nobody worked on it");
                assertEquals("completed", lazy.end(), "the agent claims success, and only the hidden test knows better");
                RunResult solved = runAlone(task, true, "baseline");
                assertTrue(solved.passed(), task.name() + ": " + solved.judge());
                assertEquals(0, solved.failedCalls(), task.name() + " had wrong calls");
                assertEquals(0.9, solved.cacheHitRate(), 1e-9);
            } catch (Exception e) {
                throw new IllegalStateException(task.name(), e);
            }
        });
    }

    /** The code of the agent and the hidden test both run in the container, with the same verdict. */
    @Test
    void unattendedGetsTheSameVerdicts() throws Exception {
        String problem = Container.problem(Processes.find("docker").orElse(null), "maven:3-eclipse-temurin-21");
        assumeTrue(problem == null, problem);
        List<EvalTask> tasks = EvalTask.loadAll(ROOT.resolve("tasks"));
        try (var threads = Executors.newFixedThreadPool(3)) { // more containers at once would only slow each other down
            var runs = tasks.stream().map(task -> threads.submit(() -> runAlone(task, true, "unattended"))).toList();
            for (var run : runs) {
                RunResult solved = run.get();
                assertTrue(solved.passed(), solved.task() + ": " + solved.judge());
                assertEquals(0, solved.failedCalls(), solved.task());
            }
        }
        RunResult lazy = runAlone(tasks.getLast(), false, "unattended");
        assertFalse(lazy.passed());
        assertFalse(lazy.judge().isBlank(), "the reason comes from the hidden test");
    }

    @Test
    void neverStartsARunThatCouldGoOverTheApprovedAmount() throws Exception {
        List<EvalTask> tasks = EvalTask.loadAll(ROOT.resolve("tasks")).subList(0, 2);
        var started = new AtomicInteger();
        // Each run may cost up to 0.50 but really costs 0.01. After two runs only 0.495 is left, so no third one.
        var results = new EvalRunner(temp, (model, tracer) -> {
            if (model.equals("claude-sonnet-5-6")) started.incrementAndGet(); // the subagents have a client of their own
            try {
                return new OracleLlm(null, null);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, 0.515, QUIET).run(EvalMain.variants(ROOT, List.of("baseline")), tasks, 5, 1);
        assertEquals(2, started.get());
        assertEquals(2, results.size());
    }

    @Test
    void everyVariantIsAValidSetting() throws Exception {
        var variants = EvalMain.variants(ROOT, null);
        assertEquals(6, variants.size());
        for (var variant : variants) assertEquals(0.50, variant.config().limits().maxCostUsd(), variant.name());
    }
}
