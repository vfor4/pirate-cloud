package agent.skills;

import agent.loop.CancelToken;
import agent.tools.Access;
import agent.tools.Proposal;
import agent.tools.Tool;
import agent.tools.ToolOutcome;
import agent.tools.ToolSpec;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;

public final class SkillTool implements Tool {

    private static final ToolSpec SPEC = ToolSpec.of("Skill", """
            Loads the full instructions of a skill. You find the available skills in the first messages.

            Use it as soon as a request fits the description of a skill, before you do anything else for it. Load a \
            skill only once. Do not load one only to see what is inside.""", """
            {"type": "object", "required": ["name"], "additionalProperties": false, "properties": {
              "name": {"type": "string", "description": "The name from the list of skills"}}}""");

    private final Skills skills;

    public SkillTool(Skills skills) {
        this.skills = skills;
    }

    @Override
    public ToolSpec spec() {
        return SPEC;
    }

    @Override
    public Access access() {
        return Access.READ;
    }

    @Override
    public Proposal propose(JsonNode input) {
        String name = input.get("name").asText();
        return Proposal.reading("", name);
    }

    @Override
    public ToolOutcome run(JsonNode input, CancelToken cancel) throws IOException {
        String name = input.get("name").asText();
        return ToolOutcome.ok("[Skill " + name + ". Follow it for the current request.]\n" + skills.instructions(name));
    }
}
