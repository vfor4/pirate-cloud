package agent;

import agent.config.Config;
import agent.context.SystemPrompt;
import agent.llm.AnthropicLlmClient;
import agent.llm.LlmRequest;
import agent.llm.PriceTable;
import agent.llm.RetryPolicy;
import agent.loop.AgentLoop;
import agent.loop.ToolExecutor;
import agent.permission.Approver;
import agent.permission.Mode;
import agent.permission.PermissionGate;
import agent.permission.Rule;
import agent.permission.RulePermissionEngine;
import agent.permission.RuleStore;
import agent.permission.Workspace;
import agent.session.AgentSession;
import agent.session.Checkpoints;
import agent.session.UserMessageBuilder;
import agent.tools.BashTool;
import agent.tools.EditTool;
import agent.tools.FileChanges;
import agent.tools.GlobTool;
import agent.tools.GrepTool;
import agent.tools.ProjectFiles;
import agent.tools.ReadLog;
import agent.tools.ReadTool;
import agent.tools.Shell;
import agent.tools.TextFiles;
import agent.tools.Tool;
import agent.tools.ToolRegistry;
import agent.tools.WriteTool;
import agent.trace.FileTracer;
import agent.trace.Redactor;
import agent.ui.EventSink;
import com.anthropic.client.AnthropicClientAsync;
import com.anthropic.client.okhttp.AnthropicOkHttpClientAsync;
import com.anthropic.core.Timeout;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Builds the agent and connects its parts. The terminal, VS Code and the tests all get the same one. */
public final class AgentFactory {

    /**
     * What differs from start to start.
     *
     * @param home the agent's own folder, outside every project
     * @param allow extra allow rules for this run
     * @param steps hears about each new trace entry
     */
    public record Setup(
            Config config, Path workspace, Path home, Mode mode, List<Rule> allow, Approver approver,
            EventSink events, FileTracer.Listener steps) {}

    private AgentFactory() {}

    public static Path defaultHome() {
        return Path.of(System.getProperty("user.home"), ".coding-agent");
    }

    public static AgentSession open(Setup setup) throws IOException {
        Config config = setup.config();
        Workspace workspace = new Workspace(setup.workspace());
        String sessionId = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"));
        Path home = setup.home();
        EventSink events = setup.events();
        var tracer = new FileTracer(home.resolve("traces").resolve(sessionId + ".jsonl"), setup.steps());
        var rules = new RuleStore(home.resolve("projects").resolve(folderName(workspace)).resolve("permissions.json"),
                setup.allow());
        var permissions = new PermissionGate(new RulePermissionEngine(), rules, setup.approver(), setup.mode());
        var settings = new AnthropicLlmClient.Settings(config.models().main(), config.effort(),
                config.maxOutputTokens(), Duration.ofSeconds(config.idleTimeoutSeconds()),
                Duration.ofMinutes(config.totalTimeoutMinutes()));
        AnthropicClientAsync sdk = AnthropicOkHttpClientAsync.builder()
                .fromEnv()
                .maxRetries(0) // our RetryPolicy does that, so that every attempt is visible
                .timeout(Timeout.builder()
                        .connect(Duration.ofSeconds(15))
                        .read(settings.idleTimeout())
                        .request(settings.totalTimeout())
                        .build())
                .build();
        var llm = new AnthropicLlmClient(
                sdk, settings, new PriceTable(config.prices()), RetryPolicy.DEFAULT, tracer);

        ProjectFiles files = ProjectFiles.detect(workspace);
        var readLog = new ReadLog();
        var checkpoints = new Checkpoints(workspace, home.resolve("sessions").resolve(sessionId));
        var changes = new FileChanges(workspace, readLog, checkpoints);
        List<Tool> tools = new ArrayList<>(List.of(
                new ReadTool(workspace, readLog), new GlobTool(workspace, files), new GrepTool(workspace, files),
                new EditTool(changes), new WriteTool(changes)));
        Shell.findBash().ifPresentOrElse(
                bash -> tools.add(new BashTool(workspace, new Shell(bash))),
                () -> System.err.println("No bash found, so the agent cannot run commands. On Windows, install Git, "
                        + "or set AGENT_BASH."));
        var registry = new ToolRegistry(tools);
        var redactor = new Redactor(Arrays.asList(
                System.getenv("ANTHROPIC_API_KEY"), System.getenv("ANTHROPIC_AUTH_TOKEN")));
        var executor = new ToolExecutor(
                registry, permissions, events, redactor, tracer, config.maxToolResultChars());

        String system = SystemPrompt.build(workspace);
        var loop = new AgentLoop(llm, history -> new LlmRequest(system, registry.specs(), history.messages()),
                executor, config.limits(), events);
        return new AgentSession(sessionId, loop, permissions, checkpoints, readLog,
                new UserMessageBuilder(workspace, redactor));
    }

    /** The project's name for people, plus a hash of its full path, because two projects can have the same name. */
    private static String folderName(Workspace workspace) {
        String hash = TextFiles.hash(workspace.root().toString().getBytes(StandardCharsets.UTF_8)).substring(0, 12);
        return workspace.root().getFileName() + "-" + hash;
    }
}
