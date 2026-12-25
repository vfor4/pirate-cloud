package agent.testing;

import agent.AgentFactory;
import agent.config.Config;
import agent.loop.CancelToken;
import agent.loop.TurnResult;
import agent.message.Block;
import agent.message.Msg;
import agent.permission.Approver;
import agent.permission.Mode;
import agent.session.AgentSession;
import agent.ui.AgentEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** The complete agent, put together exactly like the real one, on real files. Only the model is scripted. */
public final class TestAgent {

    public static final Approver ALLOW_ALL = request -> new Approver.AllowOnce();

    public final FakeLlmClient llm = new FakeLlmClient();
    /** The model of the subagents. */
    public final FakeLlmClient helper = new FakeLlmClient();
    public final List<AgentEvent> events = new CopyOnWriteArrayList<>();
    public final AgentSession session;
    public final Path project;
    public final Path home;

    public TestAgent(Path temp, Approver approver) throws IOException {
        this(temp, approver, null, null);
    }

    /**
     * @param config JSON that replaces some of the default settings, or null
     * @param resume id of an old session, or null
     */
    public TestAgent(Path temp, Approver approver, String config, String resume) throws IOException {
        project = Files.createDirectories(temp.resolve("project")).toRealPath();
        home = temp.resolve("home");
        Path file = null;
        if (config != null) file = Files.writeString(temp.resolve("config.json"), config);
        Config settings = Config.load(file);
        session = AgentFactory.open(new AgentFactory.Setup(settings, project, home, Mode.DEFAULT, List.of(),
                approver, events::add, (number, entry) -> {}, resume), 
                (model, tracer) -> model.equals(settings.models().small()) ? helper : llm);
    }

    public void write(String path, String text) throws IOException {
        Path file = project.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    public String read(String path) throws IOException {
        return Files.readString(project.resolve(path));
    }

    /** Lets the model make these calls, one per step, and returns the result of each. */
    public List<Block.ToolResult> turn(Block.ToolUse... calls) {
        int first = llm.requests().size();
        for (Block.ToolUse call : calls) llm.calls(call);
        llm.says("done");
        TurnResult result = session.runTurn("Go", new CancelToken());
        if (!result.text().equals("done")) throw new AssertionError("The turn ended with " + result);
        List<Block.ToolResult> results = new ArrayList<>();
        for (int i = 1; i <= calls.length; i++) {
            var message = (Msg.User) llm.lastMessageOfRequest(first + i);
            results.add((Block.ToolResult) message.blocks().getFirst());
        }
        return results;
    }

    /** All text the model got in one request, for tests that only ask whether something is in there. */
    public String request(int index) {
        return llm.requests().get(index).messages().toString();
    }
}
