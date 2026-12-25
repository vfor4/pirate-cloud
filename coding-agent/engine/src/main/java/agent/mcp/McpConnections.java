package agent.mcp;

import agent.config.UserSettings.McpServer;
import agent.tools.Processes;
import agent.tools.Tool;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The MCP servers of one session. An MCP server is a program that offers tools and speaks JSON over stdin and stdout.
 *
 * <p>The list of tools is read once. It must not change during a session, because thinking blocks are signed against
 * it.
 */
public final class McpConnections implements AutoCloseable {

    private static final Duration START_LIMIT = Duration.ofSeconds(20);
    private static final Duration CALL_LIMIT = Duration.ofSeconds(120);

    private final List<McpSyncClient> clients = new ArrayList<>();
    private final List<Tool> tools = new ArrayList<>();

    private McpConnections() {}

    /**
     * For a background task: only the listed tools, and only the servers behind them. The servers are programs on this
     * computer, so none starts without need.
     */
    public static McpConnections open(Map<String, McpServer> servers, List<String> onlyTools) {
        Map<String, McpServer> needed = new TreeMap<>(servers);
        needed.keySet().removeIf(name -> onlyTools.stream().noneMatch(tool -> tool.startsWith("mcp__" + name + "__")));
        McpConnections connections = open(needed);
        connections.tools.removeIf(tool -> !onlyTools.contains(tool.spec().name()));
        return connections;
    }

    /** Starts all servers. One that does not work is left out with a message, and the agent works without it. */
    public static McpConnections open(Map<String, McpServer> servers) {
        var connections = new McpConnections();
        // Always in the same order, because the tools are the start of the cached prompt.
        new TreeMap<>(servers).forEach((name, server) -> {
            try {
                connections.connect(name, server);
            } catch (IOException | RuntimeException e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                System.err.println("The MCP server " + name + " is not used: " + cause.getMessage());
            }
        });
        return connections;
    }

    private void connect(String name, McpServer server) throws IOException {
        var parameters = ServerParameters.builder(program(server.command())).args(server.args()).env(server.env()).build();
        var transport = new StdioClientTransport(parameters, McpJsonDefaults.getMapper()) {
            @Override
            protected ProcessBuilder getProcessBuilder() {
                ProcessBuilder builder = super.getProcessBuilder();
                Processes.removeApiKey(builder); // the SDK passes on our whole environment
                return builder;
            }
        };
        transport.setStdErrorHandler(line -> System.err.println("[mcp " + name + "] " + line));
        McpSyncClient client = McpClient.sync(transport)
                .clientInfo(new McpSchema.Implementation("mini-coding-agent", "0.1"))
                .initializationTimeout(START_LIMIT).requestTimeout(CALL_LIMIT)
                .build();
        try {
            client.initialize();
            List<Tool> found = new ArrayList<>();
            for (McpSchema.Tool tool : client.listTools().tools()) { // follows all pages
                String problem = McpTool.problem(name, tool);
                if (problem == null) found.add(new McpTool(client, name, tool));
                else System.err.println("The tool " + tool.name() + " of the MCP server " + name + " is not used: " + problem);
            }
            tools.addAll(found);
            clients.add(client);
        } catch (RuntimeException e) {
            client.close();
            throw e;
        }
    }

    /** A bare name such as "node" is looked up in PATH by us, because Windows would try the current folder first. */
    private static String program(String command) throws IOException {
        if (Path.of(command).isAbsolute()) return command;
        return Processes.find(command).orElseThrow(() -> new IOException(
                "there is no program '" + command + "' in PATH. Use its full path.")).toString();
    }

    public List<Tool> tools() {
        return List.copyOf(tools);
    }

    @Override
    public void close() {
        for (McpSyncClient client : clients) {
            if (!client.closeGracefully()) client.close();
        }
    }
}
