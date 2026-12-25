package agent.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * The file settings.json in the agent's own folder: programs that you want the agent to start.
 *
 * <p>There is no such file inside a project, on purpose. Otherwise you would run a stranger's program by just opening
 * a cloned repository.
 */
public record UserSettings(HookSettings hooks, Map<String, McpServer> mcpServers) {

    public static final String FILE = "settings.json";
    public static final UserSettings NONE = new UserSettings(null, null);

    public UserSettings {
        if (hooks == null) hooks = new HookSettings(null, null, null);
        mcpServers = mcpServers == null ? Map.of() : Map.copyOf(mcpServers);
    }

    public record HookSettings(List<Hook> beforeTool, List<Hook> afterTool, List<Hook> stop) {
        public HookSettings {
            beforeTool = beforeTool == null ? List.of() : List.copyOf(beforeTool);
            afterTool = afterTool == null ? List.of() : List.copyOf(afterTool);
            stop = stop == null ? List.of() : List.copyOf(stop);
        }

        public boolean isEmpty() {
            return beforeTool.isEmpty() && afterTool.isEmpty() && stop.isEmpty();
        }
    }

    /**
     * @param tool names of tools, separated by {@code |}. Null means every tool.
     * @param command runs in bash, in the project's folder
     */
    public record Hook(String tool, String command, int timeoutSeconds) {
        private static final int DEFAULT_SECONDS = 60;

        public Hook {
            if (command == null || command.isBlank()) throw new IllegalArgumentException("A hook needs a command");
            if (timeoutSeconds <= 0) timeoutSeconds = DEFAULT_SECONDS;
        }

        public boolean isFor(String name) {
            return tool == null || List.of(tool.split("\\|")).contains(name);
        }
    }

    /** A program that offers more tools, see modelcontextprotocol.io. */
    public record McpServer(String command, List<String> args, Map<String, String> env) {
        public McpServer {
            if (command == null || command.isBlank()) throw new IllegalArgumentException("An MCP server needs a command");
            args = args == null ? List.of() : List.copyOf(args);
            env = env == null ? Map.of() : Map.copyOf(env);
        }
    }

    public static UserSettings load(Path home) throws IOException {
        Path file = home.resolve(FILE);
        if (!Files.exists(file)) return NONE;
        try {
            return new ObjectMapper().readValue(Files.readString(file), UserSettings.class);
        } catch (IOException e) {
            // Not ignored: a hook that should protect you must not be missing silently.
            throw new IOException("Cannot use " + file + ": " + e.getMessage(), e);
        }
    }
}
