package agent.testing;

import agent.loop.CancelToken;
import agent.tools.Access;
import agent.tools.Preview;
import agent.tools.Proposal;
import agent.tools.Tool;
import agent.tools.ToolOutcome;
import agent.tools.ToolSpec;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** A tool with one required text parameter, "value". The test decides what it does. */
public final class FakeTool implements Tool {

    public interface Action {
        String run(String value) throws Exception;
    }

    private final ToolSpec spec;
    private final Access access;
    private final Action action;
    private final AtomicInteger runs = new AtomicInteger();

    public FakeTool(String name, Access access, Action action) {
        this.spec = new ToolSpec(name, "A test tool", FakeLlmClient.JSON.valueToTree(Map.of(
                "type", "object",
                "properties", Map.of("value", Map.of("type", "string")),
                "required", List.of("value"))));
        this.access = access;
        this.action = action;
    }

    /** How often the tool really ran. */
    public int runs() {
        return runs.get();
    }

    @Override
    public ToolSpec spec() {
        return spec;
    }

    @Override
    public Access access() {
        return access;
    }

    @Override
    public Proposal propose(JsonNode input) {
        String value = input.get("value").asText();
        return new Proposal(value, value, new Preview.Other(value));
    }

    @Override
    public ToolOutcome run(JsonNode input, CancelToken cancel) throws Exception {
        runs.incrementAndGet();
        return ToolOutcome.ok(action.run(input.get("value").asText()));
    }
}
