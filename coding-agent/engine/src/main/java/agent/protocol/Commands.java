package agent.protocol;

import agent.loop.CancelToken;
import agent.session.AgentSession;
import agent.session.Checkpoints;
import agent.session.SessionStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** The slash commands of the chat panel. */
final class Commands {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final AgentSession session;

    private final SessionStore store;
    private final Path workspace;

    Commands(AgentSession session, SessionStore store, Path workspace) {
        this.session = session;
        this.store = store;
        this.workspace = workspace;
    }

    /** @param cancel only {@code compact} takes long enough to need it */
    JsonNode run(String name, JsonNode args, CancelToken cancel) throws IOException {
        return JSON.valueToTree(switch (name) {
            case "clear" -> {
                session.clear();
                yield Map.of();
            }
            case "rewind" -> args.has("to") ? rewind(args.get("to").asInt()) : Map.of("requests", session.requests());
            case "compact" -> Map.of("text", session.compact(cancel));
            case "context" -> Map.of("text", session.contextReport());
            case "cost" -> Map.of("text", session.costReport());
            // The list only. To go on with one, the extension starts a new engine for it.
            case "resume" -> Map.of("sessions", store.list(workspace).stream()
                    .filter(entry -> !entry.id().equals(session.id())).toList());
            default -> throw new IllegalArgumentException("Unknown command /" + name);
        });
    }

    private Map<String, List<String>> rewind(int number) throws IOException {
        Checkpoints.Restored result = session.rewind(number);
        return Map.of("restored", result.restored(), "kept", result.kept());
    }
}
