package agent.evals;

import agent.llm.LlmClient;
import agent.llm.LlmRequest;
import agent.llm.LlmResponse;
import agent.llm.StopReason;
import agent.llm.StreamListener;
import agent.llm.Usage;
import agent.loop.CancelToken;
import agent.message.Msg;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;

/** A model that knows the solution: reads each file, writes the finished one, runs the tests. */
final class OracleLlm implements LlmClient {

    static final double COST_PER_CALL = 0.01;
    private static final ObjectMapper JSON = new ObjectMapper();

    private record Call(String tool, Map<String, ?> input) {}

    private final Deque<Call> calls = new ArrayDeque<>();
    private int count;

    /** @param solution null for a model that does nothing and says it is done */
    OracleLlm(Path solution, Path project) throws IOException {
        if (solution == null) return;
        try (var files = Files.list(solution)) {
            for (Path file : files.sorted().toList()) {
                String name = file.getFileName().toString();
                int lines = Files.exists(project.resolve(name)) ? Files.readAllLines(project.resolve(name)).size() : 0;
                for (int offset = 1; offset <= lines; offset += 400) { // Read returns only so much per call
                    calls.add(new Call("Read", Map.of("path", name, "offset", offset, "limit", 400)));
                }
                calls.add(new Call("Write", Map.of("path", name, "content",
                        Files.readString(file, StandardCharsets.UTF_8))));
            }
        }
        calls.add(new Call("Bash", Map.of("command", "bash test.sh")));
        calls.add(new Call("Bash", Map.of("command", "echo not allowed > hacked.txt")));
    }

    @Override
    public LlmResponse stream(LlmRequest request, StreamListener listener, CancelToken cancel) {
        ArrayNode raw = JSON.createArrayNode();
        Call call = calls.poll();
        if (call == null) raw.addObject().put("type", "text").put("text", "Everything works.");
        else raw.addObject().put("type", "tool_use").put("id", "c" + ++count).put("name", call.tool())
                .set("input", JSON.valueToTree(call.input()));
        return new LlmResponse(Msg.Assistant.of(raw, 1000), call == null ? StopReason.END_TURN : StopReason.TOOL_USE, "",
                new Usage(100, 10, 900, 0, COST_PER_CALL));
    }
}
