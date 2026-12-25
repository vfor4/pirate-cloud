package agent.evals;

import agent.AgentFactory;
import agent.Unattended;
import agent.config.Config;
import agent.loop.CancelToken;
import agent.loop.TurnResult;
import agent.permission.Approver;
import agent.permission.Mode;
import agent.permission.Rule;
import agent.session.AgentSession;
import agent.tools.Container;
import agent.tools.Processes;
import agent.tools.ToolStatus;
import agent.trace.FileTracer;
import agent.ui.AgentEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.DoubleAdder;

/** Runs every task with every variant several times, each time on a fresh copy, and lets the hidden test judge. */
public final class EvalRunner {

    static final String RESULTS = "results.jsonl";
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * @param settings the files with the settings of this variant
     * @param container where commands and the hidden test run, or null for this computer. With a container, the agent
     *     works as in a background task: in the mode "unattended", and every command is allowed.
     */
    public record Variant(String name, List<Path> settings, Container.Settings container) {
        Config config() throws IOException {
            return Config.loadLayers(settings);
        }
    }

    private record Job(Variant variant, EvalTask task, int run) {}

    private final Path folder;
    private final AgentFactory.LlmFactory llms;
    private final double approvedUsd;
    private final PrintStream log;
    private final List<RunResult> results = new ArrayList<>();

    // Guarded by this
    private double spent;
    private double reserved;
    private boolean outOfMoney;

    /**
     * @param folder everything goes in here: projects, traces and results
     * @param llms the model, or null for the real one
     * @param approvedUsd what you allowed to spend. No run starts that could go over it.
     */
    public EvalRunner(Path folder, AgentFactory.LlmFactory llms, double approvedUsd, PrintStream log) {
        this.folder = folder;
        this.llms = llms;
        this.approvedUsd = approvedUsd;
        this.log = log;
    }

    public List<RunResult> run(List<Variant> variants, List<EvalTask> tasks, int runs, int parallel)
            throws IOException, InterruptedException {
        Files.createDirectories(folder);
        List<Job> jobs = new ArrayList<>();
        // Variants take turns. If the money runs out early, all of them have about the same number of runs.
        for (int run = 1; run <= runs; run++) {
            for (EvalTask task : tasks) for (Variant variant : variants) jobs.add(new Job(variant, task, run));
        }
        ExecutorService threads = Executors.newFixedThreadPool(parallel);
        for (Job job : jobs) threads.submit(() -> runWithinBudget(job, jobs.size()));
        threads.shutdown();
        threads.awaitTermination(7, TimeUnit.DAYS);
        if (outOfMoney) log.println("Stopped early: the next run could have cost more than you approved.");
        return List.copyOf(results);
    }

    private void runWithinBudget(Job job, int total) {
        double most = 0;
        try {
            most = job.variant().config().limits().maxCostUsd();
            synchronized (this) {
                if (outOfMoney || spent + reserved + most > approvedUsd) {
                    outOfMoney = true;
                    return;
                }
                reserved += most;
            }
            RunResult result = runOne(job);
            synchronized (this) {
                reserved -= most;
                spent += result.costUsd();
                results.add(result);
                Files.writeString(folder.resolve(RESULTS), JSON.writeValueAsString(result) + "\n",
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                log.printf(Locale.US, "%3d/%d  %-18s %-20s #%d  %-6s %2d steps  %5.0f s  $%.4f  (total $%.2f)%n",
                        results.size(), total, result.variant(), result.task(), result.run(),
                        result.passed() ? "passed" : "FAILED", result.steps(), result.seconds(), result.costUsd(), spent);
            }
        } catch (IOException | InterruptedException | RuntimeException e) {
            // The reserved money stays reserved: we do not know what this run has cost.
            log.println("Could not run " + job.task().name() + " with " + job.variant().name() + ": " + e);
        }
    }

    private RunResult runOne(Job job) throws IOException, InterruptedException {
        Path work = folder.resolve(job.variant().name()).resolve(job.task().name() + "-" + job.run());
        Path project = Files.createDirectories(work.resolve("project"));
        job.task().copyProject(project);
        var failedCalls = new AtomicInteger();
        var input = new DoubleAdder();
        var cached = new DoubleAdder();
        boolean alone = job.variant().container() != null;
        Container container = alone ? container(job, project, work.resolve("container")) : null;
        var setup = new AgentFactory.Setup(job.variant().config(), project, work.resolve("home"),
                alone ? Mode.UNATTENDED : Mode.ACCEPT_EDITS,
                alone ? List.of() : List.of(Rule.parse(Rule.Effect.ALLOW, "Bash(bash test.sh)")), Approver.NOBODY, event -> {
                    if (event instanceof AgentEvent.ToolFinished finished && finished.status() != ToolStatus.OK
                            && !finished.tool().equals("Bash")) { // a failing test is not a mistake in the call
                        failedCalls.incrementAndGet();
                    }
                    if (event instanceof AgentEvent.ModelCallFinished(var usage)) { // cache hits of the main agent only
                        input.add(usage.input() + usage.cacheRead() + usage.cacheWrite());
                        cached.add(usage.cacheRead());
                    }
                }, FileTracer.Listener.NONE, null,
                alone ? new Unattended("run", container, project, List.of(), false) : null);
        long start = System.nanoTime();
        TurnResult turn;
        double cost;
        try (AgentSession session = llms == null ? AgentFactory.open(setup) : AgentFactory.open(setup, llms)) {
            turn = session.runTurn(job.task().prompt(alone), new CancelToken());
            cost = session.costUsd();
        }
        double seconds = (System.nanoTime() - start) / 1e9;
        Path judging = Files.createDirectories(work.resolve("judge"));
        EvalTask.Verdict verdict = alone
                ? job.task().judge(project, judging, container(job, judging, work.resolve("judge-container")))
                : job.task().judge(project, judging);
        String judge = verdict.output().strip();
        return new RunResult(job.variant().name(), job.task().name(), job.run(), verdict.passed(),
                turn.end().name().toLowerCase(Locale.ROOT), turn.steps(), seconds, cost,
                input.sum() == 0 ? 0 : cached.sum() / input.sum(), failedCalls.get(),
                judge.substring(0, Math.min(300, judge.length())));
    }

    private static Container container(Job job, Path workspace, Path scratch) throws IOException {
        Path docker = Processes.find("docker").orElseThrow(() -> new IOException("Docker is not installed"));
        return new Container(docker, job.variant().container(), "coding-agent.eval=1", workspace, scratch);
    }

    static List<RunResult> read(Path folder) throws IOException {
        List<RunResult> results = new ArrayList<>();
        for (String line : Files.readAllLines(folder.resolve(RESULTS))) {
            results.add(JSON.readValue(line, RunResult.class));
        }
        return results;
    }
}
