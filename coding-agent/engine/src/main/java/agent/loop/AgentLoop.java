package agent.loop;

import agent.context.Compactor;
import agent.context.ContextBuilder;
import agent.hooks.Hooks;
import agent.llm.BudgetReachedException;
import agent.llm.CancelledException;
import agent.llm.LlmClient;
import agent.llm.LlmException;
import agent.llm.LlmResponse;
import agent.llm.StreamListener;
import agent.message.Block;
import agent.message.History;
import agent.message.Msg;
import agent.ui.AgentEvent;
import agent.ui.EventSink;
import java.util.List;
import java.util.Optional;

/**
 * The heart of the harness: call the model, run the tools it asks for, send back the results, and repeat until the
 * model is done.
 *
 * <p>The promise: <b>however a turn ends, the history is valid</b>, so the user can always type the next message.
 * That is why every branch below either adds an answer together with a result for each of its tool calls, or adds
 * nothing at all.
 */
public final class AgentLoop {

    /** After this many cut-off answers in one turn, the model is clearly not going to fit into the limit. */
    private static final int MAX_CUT_OFFS = 2;

    /** How often per turn a stop hook can send the agent back to work. Otherwise a strict hook would never end. */
    private static final int MAX_STOP_OBJECTIONS = 3;

    private final LlmClient llm;
    private final ContextBuilder context;
    private final Compactor compactor;
    private final ToolExecutor tools;
    private final LoopLimits limits;
    private final Hooks hooks;
    private final EventSink events;

    private final StreamListener streamToEvents = new StreamListener() {
        @Override
        public void onText(String delta) {
            events.emit(new AgentEvent.TextDelta(delta));
        }

        @Override
        public void onThinking(String delta) {
            events.emit(new AgentEvent.ThinkingDelta(delta));
        }

        @Override
        public void onRetry(String reason) {
            events.emit(new AgentEvent.StreamReset(reason));
        }
    };

    public AgentLoop(
            LlmClient llm, ContextBuilder context, Compactor compactor, ToolExecutor tools, LoopLimits limits,
            Hooks hooks, EventSink events) {
        this.llm = llm;
        this.context = context;
        this.compactor = compactor;
        this.tools = tools;
        this.limits = limits;
        this.hooks = hooks;
        this.events = events;
    }

    /** Handles one user message from start to finish. */
    public TurnResult runTurn(History history, Msg.User request, CancelToken cancel) {
        history.append(request);
        var guard = new LoopGuard(limits);
        int cutOffs = 0;
        int stopObjections = 0;
        boolean madeRoom = false;

        while (true) {
            if (cancel.isCancelled()) return finish(guard, TurnEnd.CANCELLED, "Stopped by the user.");
            Optional<TurnEnd> limit = guard.limitReached();
            if (limit.isPresent()) return finish(guard, limit.get(), describeLimit(limit.get()));

            LlmResponse response;
            try {
                if (compactor.isNeeded(history)) makeRoom(history, request, guard, "it reached the limit", cancel);
                response = llm.stream(context.build(history), streamToEvents, cancel);
            } catch (CancelledException e) {
                // Unfinished thinking and tool blocks cannot be reused, so the answer is dropped. The model still
                // has to know about it, or it would wonder why the user repeats the question.
                history.append(Msg.User.text(interruptedNote(e.partialText())));
                return finish(guard, TurnEnd.CANCELLED, "Stopped by the user.");
            } catch (LlmException e) {
                return finish(guard, e instanceof BudgetReachedException ? TurnEnd.MAX_COST : TurnEnd.ERROR,
                        e.getMessage());
            }
            guard.recordStep(response.usage());
            events.emit(new AgentEvent.ModelCallFinished(response.usage()));

            Msg.Assistant answer = response.message();
            List<Block.ToolUse> calls = answer.toolCalls();
            switch (response.stop()) {
                case END_TURN, STOP_SEQUENCE -> {
                    keepWithoutRunning(history, answer, "Not run: you ended your turn.");
                    if (stopObjections < MAX_STOP_OBJECTIONS) {
                        Optional<String> objection = hooks.onStop(answer.text(), cancel);
                        if (objection.isPresent()) {
                            stopObjections++;
                            events.emit(new AgentEvent.Notice("A stop hook sends the agent back: " + objection.get()));
                            history.append(Msg.User.text("[You are not done yet. A hook of the user checked your work "
                                    + "and reports: " + objection.get() + "]"));
                            continue;
                        }
                    }
                    return finish(guard, TurnEnd.COMPLETED,
                            answer.text().isBlank() ? "(The model gave no answer.)" : answer.text());
                }
                case TOOL_USE -> {
                    if (calls.isEmpty()) {
                        return finish(guard, TurnEnd.ERROR, "The model stopped for a tool call but sent none.");
                    }
                    if (guard.isRepeating(calls)) {
                        keepWithoutRunning(history, answer, "Not run: you already made exactly this call several "
                                + "times in a row. Use the result you have, or try something else.");
                        return finish(guard, TurnEnd.REPEATED_CALL,
                                "Stopped: the model kept repeating the same " + calls.getFirst().name() + " call.");
                    }
                    history.append(answer);
                    history.append(new Msg.User(List.copyOf(tools.runAll(calls, cancel))));
                    guard.recordCost(tools.takeCost());
                }
                case MAX_TOKENS -> {
                    // A cut-off call can look complete, for example with an empty input. So none of them may run.
                    keepWithoutRunning(history, answer, "Not run: your answer hit the output limit, so this call may "
                            + "be incomplete. Send it again in smaller steps.");
                    if (++cutOffs > MAX_CUT_OFFS) {
                        return finish(guard, TurnEnd.OUTPUT_LIMIT, "Stopped: the answer hit the output limit "
                                + cutOffs + " times.");
                    }
                    if (calls.isEmpty()) {
                        history.append(Msg.User.text("[Your answer hit the output limit. Continue where you stopped.]"));
                    }
                }
                case PAUSE_TURN -> keepWithoutRunning(history, answer, "Not run: the turn was paused.");
                case REFUSAL -> {
                    String category = response.stopDetail().isEmpty() ? "" : " (" + response.stopDetail() + ")";
                    return finish(guard, TurnEnd.REFUSED, "The model declined this request" + category + ".");
                }
                case MODEL_CONTEXT_WINDOW_EXCEEDED -> {
                    // The answer is incomplete. Drop it and ask again with a shorter conversation, but only once.
                    if (!madeRoom && makeRoom(history, request, guard, "the context window is full", cancel)) {
                        madeRoom = true;
                        continue;
                    }
                    return finish(guard, TurnEnd.CONTEXT_FULL, "The conversation no longer fits the context window.");
                }
                case SCHEMA_ENFORCEMENT_FAILED, UNKNOWN -> {
                    return finish(guard, TurnEnd.ERROR, "Unexpected stop reason " + response.stop() + " "
                            + response.stopDetail());
                }
            }
        }
    }

    private boolean makeRoom(
            History history, Msg.User request, LoopGuard guard, String reason, CancelToken cancel) {
        Compactor.Outcome outcome = compactor.compact(history, request, reason, cancel);
        guard.recordCost(outcome.costUsd());
        return outcome.done();
    }

    /** Adds the answer and, because every call needs a result, an error result for each call in it. */
    private void keepWithoutRunning(History history, Msg.Assistant answer, String reason) {
        // An answer without content, such as one that was cut off while still thinking, is not a usable message.
        if (answer.blocks().stream().allMatch(Block.Thinking.class::isInstance)) return;
        history.append(answer);
        if (!answer.toolCalls().isEmpty()) {
            history.append(new Msg.User(List.copyOf(tools.skipAll(answer.toolCalls(), reason))));
        }
    }

    private TurnResult finish(LoopGuard guard, TurnEnd end, String text) {
        var result = new TurnResult(end, text, guard.steps(), guard.costUsd());
        events.emit(new AgentEvent.TurnFinished(result));
        return result;
    }

    private String describeLimit(TurnEnd limit) {
        return limit == TurnEnd.MAX_COST
                ? "Stopped: this turn reached its cost limit of $" + limits.maxCostUsd() + "."
                : "Stopped: this turn reached its limit of " + limits.maxSteps() + " steps.";
    }

    private static String interruptedNote(String partialText) {
        return partialText.isBlank()
                ? "[The user interrupted your answer before any text was shown.]"
                : "[The user interrupted your answer. This part was shown: \"" + partialText + "\"]";
    }
}
