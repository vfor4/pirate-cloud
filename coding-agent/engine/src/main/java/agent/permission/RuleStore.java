package agent.permission;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The rules of one project. They are stored in the user's folder and not in the project. Otherwise the agent could
 * edit its own permissions, or a cloned repository could bring some along.
 */
public final class RuleStore {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Path file;
    private final List<Rule> rules = new ArrayList<>(Rule.BUILT_IN);

    /** @param extra rules for this run only, for example from the command line */
    public RuleStore(Path file, List<Rule> extra) throws IOException {
        this(file, extra, true);
    }

    /**
     * @param withAllowed false for background tasks. You gave "always allow" while you were watching, so it does not
     *     count when nobody is.
     */
    public RuleStore(Path file, List<Rule> extra, boolean withAllowed) throws IOException {
        this.file = file;
        rules.addAll(extra);
        if (!Files.exists(file)) return;
        try {
            // A broken file stops the program. Going on would silently drop the user's deny rules.
            JsonNode saved = JSON.readTree(Files.readString(file));
            for (Rule.Effect effect : Rule.Effect.values()) {
                if (effect == Rule.Effect.ALLOW && !withAllowed) continue;
                for (JsonNode text : saved.path(key(effect))) rules.add(Rule.parse(effect, text.asText()));
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new IOException("Cannot read the permission rules in " + file + ": " + e.getMessage(), e);
        }
    }

    public synchronized List<Rule> rules() {
        return List.copyOf(rules);
    }

    /** Adds an allow rule for this project, now and in future sessions. */
    synchronized void remember(Rule rule) throws IOException {
        if (rules.contains(rule)) return;
        ObjectNode saved = Files.exists(file)
                ? (ObjectNode) JSON.readTree(Files.readString(file))
                : JSON.createObjectNode();
        saved.withArray(key(rule.effect())).add(rule.text());
        Files.createDirectories(file.getParent());
        Files.writeString(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(saved));
        rules.add(rule);
    }

    private static String key(Rule.Effect effect) {
        return effect.name().toLowerCase(Locale.ROOT);
    }
}
