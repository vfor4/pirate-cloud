package agent.mcp;

import agent.loop.CancelToken;
import agent.tools.Access;
import agent.tools.Preview;
import agent.tools.Proposal;
import agent.tools.Tool;
import agent.tools.ToolOutcome;
import agent.tools.ToolSpec;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Makes a tool of an MCP server look like one of ours. So it passes the same checks and permissions. */
final class McpTool implements Tool {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private final McpSyncClient client;
    private final String server;
    private final String remoteName;
    private final ToolSpec spec;

    McpTool(McpSyncClient client, String server, McpSchema.Tool tool) {
        this.client = client;
        this.server = server;
        this.remoteName = tool.name();
        ObjectNode schema = JSON.valueToTree(tool.inputSchema());
        String description = tool.description() == null ? "" : tool.description();
        this.spec = new ToolSpec(name(server, tool), "From the MCP server " + server + ". " + description, schema);
    }

    private static String name(String server, McpSchema.Tool tool) {
        return "mcp__" + server + "__" + tool.name();
    }

    /** One bad tool would make the API reject every request, so we check before we offer it. Null means good. */
    static String problem(String server, McpSchema.Tool tool) {
        if (!name(server, tool).matches("[a-zA-Z0-9_-]{1,128}")) return "its name has characters the API does not allow";
        Map<String, Object> schema = tool.inputSchema();
        if (schema == null || !"object".equals(schema.get("type"))) return "its input is not an object";
        for (String word : List.of("oneOf", "anyOf", "allOf")) {
            if (schema.containsKey(word)) return "its schema uses " + word + " at the top, which the API does not allow";
        }
        return null;
    }

    @Override
    public ToolSpec spec() {
        return spec;
    }

    /**
     * Always EXECUTE, so the user is asked. A server can claim that a tool only reads, but nobody can check that.
     */
    @Override
    public Access access() {
        return Access.EXECUTE;
    }

    @Override
    public Proposal propose(JsonNode input) {
        return new Proposal(input.toString(), input.toString(), new Preview.Other(input.toPrettyString()));
    }

    @Override
    public ToolOutcome run(JsonNode input, CancelToken cancel) {
        McpSchema.CallToolResult result = client.callTool(
                new McpSchema.CallToolRequest(remoteName, JSON.convertValue(input, MAP)));
        String text = result.content().stream().map(McpTool::toText).collect(Collectors.joining("\n"));
        if (text.isBlank() && result.structuredContent() != null) {
            text = JSON.valueToTree(result.structuredContent()).toString();
        }
        return new ToolOutcome(text, Boolean.TRUE.equals(result.isError()), 0);
    }

    private static String toText(McpSchema.Content content) {
        return content instanceof McpSchema.TextContent text
                ? text.text()
                : "[The tool also returned " + content.type() + ", which cannot be shown here.]";
    }
}
