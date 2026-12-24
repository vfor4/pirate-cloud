package harness;

import com.anthropic.models.messages.*;
import java.util.ArrayList;
import java.util.List;

/** The heart of the harness: call the model, run the tools it asks for, repeat until it is done. */
class Agent {
    static final int MAX_STEPS = 30;

    private final Llm llm;
    private final String system;
    private final Tools tools;
    private final long compactAt;
    private List<MessageParam> history = new ArrayList<>();
    private long contextSize = 0;

    Agent(Llm llm, String system, Tools tools, long compactAt) {
        this.llm = llm;
        this.system = system;
        this.tools = tools;
        this.compactAt = compactAt;
    }

    String run(String request) {
        compactIfNeeded();
        history.add(Llm.user(request));

        for (int step = 0; step < MAX_STEPS; step++) {
            Message reply = llm.send(system, tools.definitions(), history, true);
            contextSize = Llm.contextSize(reply);
            StopReason stop = reply.stopReason().orElse(null);
            if (StopReason.REFUSAL.equals(stop)) return "[The model declined this request. Use /clear to start over.]";
            if (reply.content().isEmpty()) return "[Empty reply, stop reason: " + stop + "]";
            history.add(reply.toParam());

            // The model only *asks* for tools. The harness decides whether and how to run them.
            List<ContentBlockParam> results = new ArrayList<>();
            for (ContentBlock block : reply.content()) {
                block.toolUse().ifPresent(call -> {
                    // On any other stop reason the call may be cut off, so it must not run.
                    Tools.Result result = StopReason.TOOL_USE.equals(stop)
                            ? tools.run(call.name(), call._input())
                            : Tools.Result.error("Not run: the reply was cut off. Try a smaller step.");
                    results.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                            .toolUseId(call.id())
                            .content(result.text())
                            .isError(result.isError())
                            .build()));
                });
            }
            if (results.isEmpty()) {
                return Llm.text(reply) + (StopReason.MAX_TOKENS.equals(stop) ? "\n[Reply cut off]" : "");
            }

            // Every tool call must get a result, and all results go back in one message.
            history.add(MessageParam.ofUserOfContentBlockParams(results));
            compactIfNeeded();
        }
        return "[Stopped after " + MAX_STEPS + " steps. Say 'continue' to keep going.]";
    }

    void clear() {
        history = new ArrayList<>();
        contextSize = 0;
    }

    /** Compaction: when the history gets too long, replace it with a summary written by the model. */
    private void compactIfNeeded() {
        if (contextSize < compactAt) return;
        System.out.println("  [compacting " + contextSize + " tokens of context]");
        List<MessageParam> request = new ArrayList<>(history);
        request.add(Llm.user("""
                Summarize this conversation so you can continue it without seeing it again. Include the \
                user's goal and exact constraints, decisions made, files changed, and what is left to do."""));
        Message reply = llm.send(system, tools.definitions(), request, false);
        if (!StopReason.END_TURN.equals(reply.stopReason().orElse(null))) return; // keep the full history

        clear();
        tools.forgetReads(); // file contents are no longer in context
        history.add(Llm.user("Summary of our conversation so far:\n" + Llm.text(reply) + "\n\nContinue from here."));
    }
}
