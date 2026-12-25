package agent.loop;

import agent.hooks.Hooks;
import agent.message.Block;
import agent.permission.AccessRefusedException;
import agent.permission.PermissionGate;
import agent.tools.Access;
import agent.tools.Proposal;
import agent.tools.SchemaValidator;
import agent.tools.Tool;
import agent.tools.ToolOutcome;
import agent.tools.ToolRegistry;
import agent.tools.ToolStatus;
import agent.trace.Redactor;
import agent.trace.TraceEntry;
import agent.trace.Tracer;
import agent.ui.AgentEvent;
import agent.ui.EventSink;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.DoubleAdder;

/**
 * Runs the tool calls of one model answer.
 *
 * <p>The promise: <b>one result per call, in the same order, whatever happens.</b> The API rejects the next request
 * if a call has no result. So nothing a tool does may make {@link #runAll} throw.
 */
public final class ToolExecutor {

    /** How long a cancelled tool may take to clean up before we stop waiting for it. */
    private static final int CLEANUP_SECONDS = 5;

    /** What happened to one call. {@code permission} and {@code why} are empty if it never came to that check. */
    private record Run(ToolStatus status, String text, String permission, String why, long millis) {
        static Run failed(ToolStatus status, String text) {
            return new Run(status, text, "", "", 0);
        }
    }

    private static final Run CANCELLED = Run.failed(ToolStatus.CANCELLED, "Cancelled by the user.");

    private final ToolRegistry registry;
    private final PermissionGate permissions;
    private final Hooks hooks;
    private final EventSink events;
    private final Redactor redactor;
    private final Tracer tracer;
    private final int maxResultChars;
    private final boolean helpfulErrors;
    private final DoubleAdder cost = new DoubleAdder();

    public ToolExecutor(
            ToolRegistry registry,
            PermissionGate permissions,
            Hooks hooks,
            EventSink events,
            Redactor redactor,
            Tracer tracer,
            int maxResultChars,
            boolean helpfulErrors) {
        this.registry = registry;
        this.permissions = permissions;
        this.hooks = hooks;
        this.events = events;
        this.redactor = redactor;
        this.tracer = tracer;
        this.maxResultChars = maxResultChars;
        this.helpfulErrors = helpfulErrors;
    }

    /**
     * Neighbouring READ calls run together. Every other call runs alone. The groups keep their order: in
     * {@code Read, Edit, Read} the last read must see the edit.
     */
    public List<Block.ToolResult> runAll(List<Block.ToolUse> calls, CancelToken cancel) {
        List<Block.ToolResult> results = new ArrayList<>();
        int start = 0;
        while (start < calls.size()) {
            int end = start + 1;
            if (isRead(calls.get(start))) {
                while (end < calls.size() && isRead(calls.get(end))) end++;
            }
            results.addAll(runGroup(calls.subList(start, end), cancel));
            start = end;
        }
        return results;
    }

    /** Answers every call with the same error, without running anything. */
    public List<Block.ToolResult> skipAll(List<Block.ToolUse> calls, String reason) {
        return calls.stream().map(call -> toResult(call, Run.failed(ToolStatus.ERROR, reason))).toList();
    }

    /** What tools have spent on models of their own since the last time you asked. */
    public double takeCost() {
        return cost.sumThenReset();
    }

    private boolean isRead(Block.ToolUse call) {
        return registry.find(call.name()).map(tool -> tool.access() == Access.READ).orElse(false);
    }

    private List<Block.ToolResult> runGroup(List<Block.ToolUse> group, CancelToken cancel) {
        List<Run> runs = new ArrayList<>();
        // No try-with-resources: close() waits without a time limit, so one stuck tool could block a cancel forever.
        ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
        try {
            List<Future<Run>> futures = new ArrayList<>();
            for (Block.ToolUse call : group) futures.add(threads.submit(() -> runOne(call, cancel)));
            try (var ignored = cancel.onCancel(() -> futures.forEach(future -> future.cancel(true)))) {
                for (Future<Run> future : futures) runs.add(waitFor(future));
            }
        } finally {
            threads.shutdownNow();
            awaitCleanup(threads);
        }
        List<Block.ToolResult> results = new ArrayList<>();
        for (int i = 0; i < group.size(); i++) results.add(toResult(group.get(i), runs.get(i)));
        return results;
    }

    /** The steps are in this order on purpose. In particular, there is no way to {@code run} around the permission. */
    private Run runOne(Block.ToolUse call, CancelToken cancel) {
        Tool tool = registry.find(call.name()).orElse(null);
        if (tool == null) {
            return Run.failed(ToolStatus.ERROR,
                    "There is no tool named '" + call.name() + "'. Available tools: " + registry.names() + ".");
        }
        List<String> problems = SchemaValidator.check(tool.spec().inputSchema(), call.input());
        if (!problems.isEmpty()) {
            return Run.failed(ToolStatus.ERROR,
                    "Invalid input, the tool did not run. " + String.join(" ", problems));
        }
        if (cancel.isCancelled()) return CANCELLED;

        Proposal proposal;
        PermissionGate.Verdict verdict;
        try {
            proposal = tool.propose(call.input());
            // Before the question to the user: nobody should approve a call that is then blocked anyway.
            Optional<String> objection = hooks.beforeTool(call.name(), call.input());
            if (objection.isPresent()) {
                return new Run(ToolStatus.DENIED, "Blocked by a hook of the user: " + objection.get(), "denied",
                        "beforeTool hook", 0);
            }
            verdict = permissions.check(call.id(), call.name(), tool.access(), proposal);
        } catch (AccessRefusedException e) {
            return new Run(ToolStatus.DENIED, e.getMessage(), "denied", "workspace and secret files", 0);
        } catch (InterruptedException e) {
            return CANCELLED;
        } catch (Exception e) {
            return Run.failed(ToolStatus.ERROR, describe(e));
        }
        if (!verdict.allowed()) {
            return new Run(ToolStatus.DENIED, verdict.message(), verdict.decision(), verdict.why(), 0);
        }
        if (cancel.isCancelled()) return CANCELLED;

        events.emit(new AgentEvent.ToolStarted(call.id(), call.name(), proposal.title(), call.input()));
        long start = System.nanoTime();
        ToolOutcome outcome;
        try {
            outcome = Objects.requireNonNull(tool.run(call.input(), cancel), "The tool returned nothing");
        } catch (Exception e) {
            outcome = ToolOutcome.error(describe(e));
        }
        cost.add(outcome.costUsd());
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        String text = outcome.text();
        try {
            // In front of the output, so that it survives if a long output is cut at the end.
            text = hooks.afterTool(call.name(), call.input(), redactor.redact(text), outcome.isError())
                    .map(note -> "[A hook of the user reports: " + note + "]\n").orElse("") + text;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // cancelled, but the tool did run, so its result stays
        }
        return new Run(outcome.isError() ? ToolStatus.ERROR : ToolStatus.OK, text, verdict.decision(), verdict.why(),
                millis);
    }

    /** The model reads this and can correct itself. A plain message helps it more than a stack trace. */
    private static String describe(Exception e) {
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }

    private static Run waitFor(Future<Run> future) {
        try {
            return future.get();
        } catch (CancellationException e) {
            return CANCELLED;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return CANCELLED;
        } catch (ExecutionException e) { // an Error, such as StackOverflowError from a wild regular expression
            return Run.failed(ToolStatus.ERROR, "The tool crashed: " + e.getCause());
        }
    }

    private static void awaitCleanup(ExecutorService threads) {
        try {
            threads.awaitTermination(CLEANUP_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * The one place where tool output enters the conversation. Secrets and excess text are removed here and never
     * later, because a message that was already sent must not change.
     */
    private Block.ToolResult toResult(Block.ToolUse call, Run run) {
        String text = redactor.redact(run.text());
        // Only for an experiment. What a command printed is not our error text, so that always stays.
        boolean fromCommand = registry.find(call.name()).map(tool -> tool.access() == Access.EXECUTE).orElse(false);
        if (!helpfulErrors && run.status() == ToolStatus.ERROR && !fromCommand) text = "Error: the call failed.";
        if (text.isBlank()) text = "(no output)"; // the API rejects an empty error result
        if (text.length() > maxResultChars) {
            text = text.substring(0, maxResultChars) + "\n[Output was cut: this is the start, " + maxResultChars
                    + " of " + text.length() + " characters. Ask for a smaller part to see the rest.]";
        }
        tracer.record(new TraceEntry.ToolCall(call.id(), call.name(), call.input(), run.permission(), run.why(),
                run.status(), text, run.millis()));
        events.emit(new AgentEvent.ToolFinished(call.id(), call.name(), run.status(), text, run.millis()));
        return new Block.ToolResult(call.id(), text, run.status() != ToolStatus.OK);
    }
}
