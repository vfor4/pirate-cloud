package agent;

import agent.config.Config;
import agent.context.Compactor;
import agent.context.ContextBuilder;
import agent.context.ProjectInstructions;
import agent.context.Reminders;
import agent.context.SystemPrompt;
import agent.llm.AnthropicLlmClient;
import agent.llm.LlmClient;
import agent.llm.PriceTable;
import agent.llm.RetryPolicy;
import agent.llm.Usage;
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
import agent.session.SessionEvent;
import agent.session.SessionStore;
import agent.session.Transcript;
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
import agent.tools.TodoList;
import agent.tools.TodoWriteTool;
import agent.tools.Tool;
import agent.tools.ToolRegistry;
import agent.tools.WriteTool;
import agent.trace.FileTracer;
import agent.trace.Redactor;
import agent.trace.Tracer;
import agent.ui.AgentEvent;
import agent.ui.EventSink;
import com.anthropic.client.AnthropicClientAsync;
import com.anthropic.client.okhttp.AnthropicOkHttpClientAsync;
import com.anthropic.core.Timeout;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Builds the agent and connects its parts. The terminal, VS Code and the tests all get the same one. */
public final class AgentFactory {

    /**
     * What differs from start to start.
     *
     * @param home the agent's own folder, outside every project
     * @param allow extra allow rules for this run
     * @param steps hears about each new trace entry
     * @param resume id of the session to go on with, or null for a new one
     */
    public record Setup(
            Config config, Path workspace, Path home, Mode mode, List<Rule> allow, Approver approver,
            EventSink events, FileTracer.Listener steps, String resume) {}

    /** Connects to the model. Tests put their own in here. */
    public interface LlmFactory {
        LlmClient connect(String model, Tracer tracer);
    }

    private AgentFactory() {}

    public static Path defaultHome() {
        return Path.of(System.getProperty("user.home"), ".coding-agent");
    }

    public static AgentSession open(Setup setup) throws IOException {
        return open(setup, (model, tracer) -> connect(setup.config(), model, tracer));
    }

    public static AgentSession open(Setup setup, LlmFactory llms) throws IOException {
        Config config = setup.config();
        Path home = setup.home();
        var workspace = new Workspace(setup.workspace());
        var store = new SessionStore(home);
        String id = setup.resume() != null
                ? setup.resume()
                : LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"));
        if (setup.resume() != null && !store.exists(id)) throw new IOException("There is no session " + id + ".");
        var transcript = new Transcript(store.folder(id));
        try {
            return assemble(setup, llms, config, home, workspace, id, store.folder(id), transcript);
        } catch (IOException | RuntimeException e) {
            transcript.close();
            throw e;
        }
    }

    private static AgentSession assemble(
            Setup setup, LlmFactory llms, Config config, Path home, Workspace workspace, String id, Path sessionFolder,
            Transcript transcript) throws IOException {
        // The session needs the loop, and the loop reports what the session has to count. So the session comes later.
        var opened = new AtomicReference<AgentSession>();
        EventSink events = event -> {
            if (event instanceof AgentEvent.ModelCallFinished(Usage usage)) opened.get().count(usage);
            setup.events().emit(event);
        };
        var tracer = new FileTracer(home.resolve("traces").resolve(id + ".jsonl"), setup.steps());
        LlmClient llm = llms.connect(config.models().main(), tracer);
        var rules = new RuleStore(home.resolve("projects").resolve(folderName(workspace)).resolve("permissions.json"),
                setup.allow());
        var permissions = new PermissionGate(new RulePermissionEngine(), rules, setup.approver(), setup.mode());
        var redactor = new Redactor(Arrays.asList(
                System.getenv("ANTHROPIC_API_KEY"), System.getenv("ANTHROPIC_AUTH_TOKEN")));

        ProjectFiles files = ProjectFiles.detect(workspace);
        var readLog = new ReadLog();
        var checkpoints = new Checkpoints(workspace, sessionFolder, transcript);
        var changes = new FileChanges(workspace, readLog, checkpoints);
        var todos = new TodoList(items -> {
            transcript.write(new SessionEvent.TodosChanged(items));
            if (opened.get() != null) events.emit(new AgentEvent.TodosChanged(items)); // not while loading old ones
        });
        List<Tool> tools = new ArrayList<>(List.of(
                new ReadTool(workspace, readLog), new GlobTool(workspace, files), new GrepTool(workspace, files),
                new EditTool(changes), new WriteTool(changes)));
        if (config.features().taskList()) tools.add(new TodoWriteTool(todos));
        Shell.findBash().ifPresentOrElse(
                bash -> tools.add(new BashTool(workspace, new Shell(bash))),
                () -> System.err.println("No bash found, so the agent cannot run commands. On Windows, install Git, "
                        + "or set AGENT_BASH."));
        var registry = new ToolRegistry(tools, config.features().toolDescriptions());
        var executor = new ToolExecutor(
                registry, permissions, events, redactor, tracer, config.maxToolResultChars(),
                config.features().helpfulErrors());

        String system = SystemPrompt.build(workspace, config.features().taskList());
        var reminders = new Reminders(workspace, permissions::mode, readLog, todos, Clock.systemDefaultZone());
        var context = new ContextBuilder(system, registry.specs(), reminders);
        var instructions = new ProjectInstructions(workspace, redactor);
        var compactor = new Compactor(llm, context, instructions, todos, config.context(), events, tracer);
        var loop = new AgentLoop(llm, context, compactor, executor, config.limits(), events);
        var session = new AgentSession(id, new AgentSession.Parts(loop, compactor, context, config.context(),
                permissions, checkpoints, readLog, todos, new UserMessageBuilder(workspace, redactor, instructions),
                transcript));
        String fingerprint = TextFiles.hash((config.models().main() + system + registry.specs())
                .getBytes(StandardCharsets.UTF_8));
        session.open(workspace.root().toString(), fingerprint);
        opened.set(session);
        return session;
    }

    private static LlmClient connect(Config config, String model, Tracer tracer) {
        var settings = new AnthropicLlmClient.Settings(model, config.effort(), config.maxOutputTokens(),
                Duration.ofSeconds(config.idleTimeoutSeconds()), Duration.ofMinutes(config.totalTimeoutMinutes()));
        AnthropicClientAsync sdk = AnthropicOkHttpClientAsync.builder()
                .fromEnv()
                .maxRetries(0) // our RetryPolicy does that, so that every attempt is visible
                .timeout(Timeout.builder()
                        .connect(Duration.ofSeconds(15))
                        .read(settings.idleTimeout())
                        .request(settings.totalTimeout())
                        .build())
                .build();
        return new AnthropicLlmClient(sdk, settings, new PriceTable(config.prices()), RetryPolicy.DEFAULT, tracer);
    }

    /** The project's name for people, plus a hash of its full path, because two projects can have the same name. */
    private static String folderName(Workspace workspace) {
        String hash = TextFiles.hash(workspace.root().toString().getBytes(StandardCharsets.UTF_8)).substring(0, 12);
        return workspace.root().getFileName() + "-" + hash;
    }
}
