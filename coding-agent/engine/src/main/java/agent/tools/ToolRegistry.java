package agent.tools;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The tools the model can ask for. The order never changes, because tools are the start of the cached prompt. */
public final class ToolRegistry {

    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final boolean explained;

    public ToolRegistry(List<Tool> tools) {
        this(tools, true);
    }

    /** @param explained false to give the model only vague descriptions, for an experiment */
    public ToolRegistry(List<Tool> tools, boolean explained) {
        this.explained = explained;
        for (Tool tool : tools) {
            if (this.tools.put(tool.spec().name(), tool) != null) {
                throw new IllegalArgumentException("Two tools are named " + tool.spec().name());
            }
        }
    }

    public Optional<Tool> find(String name) {
        return Optional.ofNullable(tools.get(name));
    }

    public List<String> names() {
        return List.copyOf(tools.keySet());
    }

    public List<ToolSpec> specs() {
        return tools.values().stream().map(Tool::spec)
                .map(spec -> explained ? spec : spec.withoutExplanation()).toList();
    }
}
