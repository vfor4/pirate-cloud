package agent.subagent;

import agent.context.ProjectInstructions;
import agent.loop.AgentLoop;
import agent.loop.CancelToken;
import agent.loop.TurnEnd;
import agent.loop.TurnResult;
import agent.message.Block;
import agent.message.History;
import agent.message.Msg;
import agent.tools.Access;
import agent.tools.Proposal;
import agent.tools.Tool;
import agent.tools.ToolOutcome;
import agent.tools.ToolSpec;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Starts a second agent for a search. Its many steps stay in its own conversation, and only its final answer comes
 * back. So the main conversation stays short.
 */
public final class AgentTool implements Tool {

    private static final ToolSpec SPEC = ToolSpec.of("Agent", """
            Starts a helper that searches the project on its own and returns one final answer.

            Use it for a question that needs many searches and files, when you only need the result, for example \
            "find every place where an order is cancelled and how each one is triggered". Do not use it for a file you \
            already know, for a single search, or for code you are going to change: for that you must read it yourself.

            Good to know
            - The helper can read and search. It cannot change files, run commands or start helpers.
            - It knows nothing about this conversation. Write down everything it needs: the goal, what you know \
            already, and what the answer must contain.
            - Several calls in one step run at the same time.
            - It is a smaller model and can be wrong. Check a claim before you build on it.""", """
            {"type": "object", "required": ["title", "task"], "additionalProperties": false, "properties": {
              "title": {"type": "string", "description": "What it does, in a few words, for the user"},
              "task": {"type": "string", "description": "The complete task"}}}""");

    private final Supplier<AgentLoop> newLoop;
    private final ProjectInstructions instructions;

    /** @param newLoop makes a fresh one for each call, because calls can run at the same time */
    public AgentTool(Supplier<AgentLoop> newLoop, ProjectInstructions instructions) {
        this.newLoop = newLoop;
        this.instructions = instructions;
    }

    @Override
    public ToolSpec spec() {
        return SPEC;
    }

    /** READ, because the helper only gets tools that read. */
    @Override
    public Access access() {
        return Access.READ;
    }

    @Override
    public Proposal propose(JsonNode input) {
        return Proposal.reading("", input.get("title").asText());
    }

    @Override
    public ToolOutcome run(JsonNode input, CancelToken cancel) {
        List<Block> request = new ArrayList<>();
        instructions.agentFile().ifPresent(request::add);
        request.add(new Block.Text(input.get("task").asText()));
        TurnResult result = newLoop.get().runTurn(new History(History.Listener.NONE), new Msg.User(request), cancel);
        String text = result.end() == TurnEnd.COMPLETED
                ? result.text()
                : "The helper did not finish. " + result.text();
        return new ToolOutcome(text, result.end() != TurnEnd.COMPLETED, result.costUsd());
    }
}
