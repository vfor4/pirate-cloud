package agent.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** What the model knows about a tool. The description is a prompt: it decides when the model picks this tool. */
public record ToolSpec(String name, String description, JsonNode inputSchema) {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static ToolSpec of(String name, String description, String inputSchema) {
        try {
            return new ToolSpec(name, description, JSON.readTree(inputSchema));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Bad schema for tool " + name, e);
        }
    }
}
