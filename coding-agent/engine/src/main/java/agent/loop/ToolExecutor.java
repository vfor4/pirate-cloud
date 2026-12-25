package agent.loop;

import agent.message.Block;
import agent.tools.Access;
import agent.tools.SchemaValidator;
import agent.tools.Tool;
import agent.tools.ToolOutcome;
import agent.tools.ToolRegistry;
import agent.trace.Redactor;
import agent.trace.TraceEntry;
import agent.trace.Tracer;
import agent.ui.AgentEvent;
import agent.ui.EventSink;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Runs the tool calls of one model answer.
 *
 * <p>The promise: <b>one result per call, in the same order, whatever happens.</b> The API rejects the next request
 * if a call has no result. So nothing a tool does may make {@link #runAll} throw.
 */
public final class ToolExecutor {

    /** How long a cancelled tool may take to clean up before we stop waiting for it. */
    private static final int CLEANUP_SECONDS = 2;

    private record Run(ToolOutcome outcome, long millis) {}

    private static final Run CANCELLED = new Run(ToolOutcome.error("Cancelled by the user."), 0);

    private final ToolRegistry registry;
    private final EventSink events;
    private final Redactor redactor;
    private final Tracer tracer;
    private final int maxResultChars;

    public ToolExecutor(
            ToolRegistry registry, EventSink events, Redactor redactor, Tracer tracer, int maxResultChars) {
        this.registry = registry;
        this.events = events;
        this.redactor = redactor;
        this.tracer = tracer;
        this.maxResultChars = maxResultChars;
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
        return calls.stream().map(call -> toResult(call, new Run(ToolOutcome.error(reason), 0))).toList();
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

    private Run runOne(Block.ToolUse call, CancelToken cancel) {
        Tool tool = registry.find(call.name()).orElse(null);
        if (tool == null) {
            return new Run(ToolOutcome.error(
                    "There is no tool named '" + call.name() + "'. Available tools: " + registry.names() + "."), 0);
        }
        List<String> problems = SchemaValidator.check(tool.spec().inputSchema(), call.input());
        if (!problems.isEmpty()) {
            return new Run(ToolOutcome.error("Invalid input, the tool did not run. " + String.join(" ", problems)), 0);
        }
        if (cancel.isCancelled()) return CANCELLED;

        events.emit(new AgentEvent.ToolStarted(call.id(), call.name(), call.input()));
        long start = System.nanoTime();
        ToolOutcome outcome;
        try {
            outcome = Objects.requireNonNull(tool.run(call.input(), cancel), "The tool returned nothing");
        } catch (Exception e) {
            // The model reads this and can correct itself. A plain message helps it more than a stack trace.
            outcome = ToolOutcome.error(e.getMessage() == null ? e.toString() : e.getMessage());
        }
        return new Run(outcome, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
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
            return new Run(ToolOutcome.error("The tool crashed: " + e.getCause()), 0);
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
        String text = redactor.redact(run.outcome().text());
        if (text.isBlank()) text = "(no output)"; // the API rejects an empty error result
        if (text.length() > maxResultChars) {
            text = text.substring(0, maxResultChars) + "\n[Output was cut: this is the start, " + maxResultChars
                    + " of " + text.length() + " characters. Ask for a smaller part to see the rest.]";
        }
        boolean isError = run.outcome().isError();
        tracer.record(new TraceEntry.ToolCall(call.id(), call.name(), call.input(), text, isError, run.millis()));
        events.emit(new AgentEvent.ToolFinished(call.id(), call.name(), text, isError));
        return new Block.ToolResult(call.id(), text, isError);
    }
}
