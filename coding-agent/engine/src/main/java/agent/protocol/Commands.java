package agent.protocol;

import agent.session.AgentSession;
import agent.session.Checkpoints;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/** The slash commands of the chat panel. */
final class Commands {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final AgentSession session;

    Commands(AgentSession session) {
        this.session = session;
    }

    JsonNode run(String name, JsonNode args) throws IOException {
        return JSON.valueToTree(switch (name) {
            case "clear" -> {
                session.clear();
                yield Map.of();
            }
            case "rewind" -> args.has("to") ? rewind(args.get("to").asInt()) : Map.of("requests", session.requests());
            default -> throw new IllegalArgumentException("Unknown command /" + name);
        });
    }

    private Map<String, List<String>> rewind(int number) throws IOException {
        Checkpoints.Restored result = session.rewind(number);
        return Map.of("restored", result.restored(), "kept", result.kept());
    }
}
