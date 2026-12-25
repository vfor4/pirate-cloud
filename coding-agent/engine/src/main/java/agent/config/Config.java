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
        int maxToolResultChars,
        Compactor.Settings context,
        Map<String, List<PriceTable.Price>> prices) {

    /** @param main does the work. @param small is for subagents (Phase 6). */
    public record Models(String main, String small) {}

    /** Loads the defaults. If {@code override} is given, the values in that file replace them one by one. */
    public static Config load(Path override) throws IOException {
        ObjectMapper json = new ObjectMapper();
        try (InputStream defaults = Config.class.getResourceAsStream("/default-config.json")) {
            JsonNode tree = json.readTree(defaults);
            if (override != null) merge((ObjectNode) tree, json.readTree(Files.readString(override)));
            return json.treeToValue(tree, Config.class); // fails on a misspelled setting
        }
    }

    private static void merge(ObjectNode target, JsonNode changes) {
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
