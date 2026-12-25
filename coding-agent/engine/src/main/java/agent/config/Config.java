package agent.config;

import agent.context.Compactor;
import agent.llm.PriceTable;
import agent.loop.LoopLimits;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Everything you may want to change without touching code. The defaults are in default-config.json. */
public record Config(
        Models models,
        String effort,
        long maxOutputTokens,
        int idleTimeoutSeconds,
        int totalTimeoutMinutes,
        LoopLimits limits,
        LoopLimits subagentLimits,
        int maxToolResultChars,
        Compactor.Settings context,
        Features features,
        Map<String, List<PriceTable.Price>> prices) {

    /**
     * Parts of the harness that can be switched off to measure what they are worth. See evals/.
     *
     * @param taskList the tool TodoWrite
     * @param toolDescriptions explain when and how to use a tool, instead of one vague sentence
     * @param helpfulErrors say what was wrong with a call and how to fix it, instead of only that it failed
     */
    public record Features(boolean taskList, boolean toolDescriptions, boolean helpfulErrors) {}

    /** @param main does the work. @param small is for subagents. */
    public record Models(String main, String small) {}

    /** Loads the defaults. If {@code override} is given, the values in that file replace them one by one. */
    public static Config load(Path override) throws IOException {
        return loadLayers(override == null ? List.of() : List.of(override));
    }

    /** Several files with settings. Later ones win. */
    public static Config loadLayers(List<Path> overrides) throws IOException {
        ObjectMapper json = new ObjectMapper();
        try (InputStream defaults = Config.class.getResourceAsStream("/default-config.json")) {
            JsonNode tree = json.readTree(defaults);
            for (Path override : overrides) merge((ObjectNode) tree, json.readTree(Files.readString(override)));
            return json.treeToValue(tree, Config.class); // fails on a misspelled setting
        }
    }

    /** For a background task, which has limits of its own. */
    public Config withLimits(LoopLimits changed) {
        return new Config(models, effort, maxOutputTokens, idleTimeoutSeconds, totalTimeoutMinutes, changed,
                subagentLimits, maxToolResultChars, context, features, prices);
    }

    /** Puts the values of {@code changes} over those of {@code target}, also in nested objects. */
    public static void merge(ObjectNode target, JsonNode changes) {
        changes.properties().forEach(change -> {
            JsonNode old = target.get(change.getKey());
            if (old instanceof ObjectNode oldObject && change.getValue().isObject()) {
                merge(oldObject, change.getValue());
            } else {
                target.set(change.getKey(), change.getValue());
            }
        });
    }
}
