package agent.testing;

import agent.llm.LlmRequest;
import agent.loop.AgentLoop;
import agent.loop.CancelToken;
import agent.loop.LoopLimits;
import agent.loop.ToolExecutor;
import agent.loop.TurnResult;
import agent.message.Block;
import agent.message.Msg;
import agent.permission.PermissionGate;
import agent.permission.Workspace;
import agent.session.AgentSession;
import agent.session.Checkpoints;
import agent.session.UserMessageBuilder;
import agent.tools.BashTool;
import agent.tools.EditTool;
import agent.tools.FileChanges;
import agent.tools.ReadLog;
import agent.tools.ReadTool;
import agent.tools.Shell;
import agent.tools.ToolRegistry;
import agent.tools.WriteTool;
import agent.trace.Redactor;
import agent.trace.Tracer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The real session with real tools on real files. Only the model is scripted. */
public final class TestAgent {

    public final FakeLlmClient llm = new FakeLlmClient();
    public final AgentSession session;
    public final Path project;

    public TestAgent(Path temp, PermissionGate permissions) throws IOException {
        var workspace = new Workspace(Files.createDirectories(temp.resolve("project")));
        project = workspace.root();
        var readLog = new ReadLog();
        var checkpoints = new Checkpoints(workspace, temp.resolve("copies"));
        var changes = new FileChanges(workspace, readLog, checkpoints);
        var tools = new ArrayList<agent.tools.Tool>(
                List.of(new ReadTool(workspace, readLog), new EditTool(changes), new WriteTool(changes)));
        Shell.findBash().ifPresent(bash -> tools.add(new BashTool(workspace, new Shell(bash))));
        var registry = new ToolRegistry(tools);
        var executor = new ToolExecutor(
                registry, permissions, event -> {}, new Redactor(List.of("top-secret-value")), Tracer.NONE, 30_000);
        var loop = new AgentLoop(llm, history -> new LlmRequest("system", registry.specs(), history.messages()),
                executor, LoopLimits.DEFAULT, event -> {});
        session = new AgentSession("test", loop, permissions, checkpoints, readLog,
                new UserMessageBuilder(workspace, new Redactor(List.of())));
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
}
