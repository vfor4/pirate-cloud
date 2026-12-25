package agent.background;

import agent.config.Config;
import agent.tools.Container;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The file background.json in the agent's own folder. It is never read from a project, because it decides what runs by
 * itself and what it may cost.
 *
 * @param parallel how many tasks work at the same time
 * @param maxDailyCostUsd for all tasks together
 * @param defaults for projects that are not listed
 * @param projects by folder. Missing values come from the defaults.
 */
public record BackgroundSettings(
        int parallel, double maxDailyCostUsd, Project defaults, Map<String, Project> projects) {

    public static final String FILE = "background.json";

    /**
     * @param setup runs once before the agent starts, with network, to download what the project needs. May be null.
     * @param test decides whether the result works. May be null, then nobody checks.
     * @param stepMinutes time limit for the setup and for the test, each
     * @param maxMinutes time limit for the work of the agent
     * @param maxSameFailure the agent stops when a command has failed in the same way this many times
     * @param mcpTools full names, such as {@code mcp__notes__add_note}
     * @param userHooks your hooks run on your computer, so they are off unless you want them
     */
    public record Project(
            String image, double cpus, int memoryMb, String setup, String test, int stepMinutes, int maxSteps,
            double maxCostUsd, int maxMinutes, int maxSameFailure, List<String> mcpTools, boolean userHooks,
            List<Schedule> schedules) {

        Container.Settings container() {
            return new Container.Settings(image, cpus, memoryMb);
        }
    }

    /**
     * @param name part of the id of its tasks
     * @param at such as "02:30", in your time zone
     * @param days such as ["MON", "THU"]. Empty means every day.
     */
    public record Schedule(String name, String at, List<String> days, String task) {
        public Schedule {
            days = days == null ? List.of() : List.copyOf(days);
        }
    }

    public static BackgroundSettings load(Path home) throws IOException {
        ObjectMapper json = new ObjectMapper();
        Path file = home.resolve(FILE);
        try (InputStream defaults = BackgroundSettings.class.getResourceAsStream("/default-background.json")) {
            ObjectNode tree = (ObjectNode) json.readTree(defaults);
            if (Files.exists(file)) Config.merge(tree, json.readTree(Files.readString(file)));
            ObjectNode projects = (ObjectNode) tree.get("projects");
            for (String name : new ArrayList<>(names(projects))) {
                ObjectNode project = tree.get("defaults").deepCopy();
                Config.merge(project, projects.get(name));
                projects.set(name, project);
            }
            return json.treeToValue(tree, BackgroundSettings.class); // fails on a misspelled setting
        } catch (IOException e) {
            throw new IOException("Cannot use " + file + ": " + e.getMessage(), e);
        }
    }

    private static List<String> names(JsonNode object) {
        List<String> names = new ArrayList<>();
        object.fieldNames().forEachRemaining(names::add);
        return names;
    }

    public Project of(Path project) {
        for (var entry : projects.entrySet()) if (Path.of(entry.getKey()).normalize().equals(project)) return entry.getValue();
        return defaults;
    }
}
