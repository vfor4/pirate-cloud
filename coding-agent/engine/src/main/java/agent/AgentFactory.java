package agent;

import agent.config.Config;
import agent.config.UserSettings;
import agent.context.Compactor;
import agent.context.ContextBuilder;
import agent.context.ProjectInstructions;
import agent.context.Reminders;
import agent.context.SystemPrompt;
import agent.hooks.Hooks;
import agent.llm.AnthropicLlmClient;
import agent.llm.LlmClient;
import agent.llm.PriceTable;
import agent.llm.RetryPolicy;
import agent.llm.Usage;
import agent.loop.AgentLoop;
import agent.loop.ToolExecutor;
import agent.mcp.McpConnections;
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
import agent.skills.SkillTool;
import agent.skills.Skills;
import agent.subagent.AgentTool;
import agent.tools.BashTool;
import agent.tools.CommandRunner;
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
import java.util.Optional;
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
     * @param unattended null if somebody is there to approve things
     */
    public record Setup(
            Config config, Path workspace, Path home, Mode mode, List<Rule> allow, Approver approver,
            EventSink events, FileTracer.Listener steps, String resume, Unattended unattended) {

        /** For a session with a person. */
        public Setup(
                Config config, Path workspace, Path home, Mode mode, List<Rule> allow, Approver approver,
                EventSink events, FileTracer.Listener steps, String resume) {
            this(config, workspace, home, mode, allow, approver, events, steps, resume, null);
        }

        public Setup {
            if ((mode == Mode.UNATTENDED) != (unattended != null)) {
                throw new IllegalArgumentException("The mode unattended needs an isolated place for its commands");
            }
            if (unattended != null && unattended.commands() instanceof Shell) {
                throw new IllegalArgumentException("Without a person, commands must not run on this computer");
            }
        }
    }

    /** Connects to the model. Tests put their own in here. */
    public interface LlmFactory {
        LlmClient connect(String model, Tracer tracer);
    }

    private AgentFactory() {}

    public static Path defaultHome() {
        return Path.of(System.getProperty("user.home"), ".coding-agent");
    }

    public static AgentSession open(Setup setup) throws IOException {
        return open(setup, realModels(setup.config()));
    }

    public static LlmFactory realModels(Config config) {
        return (model, tracer) -> connect(config, model, tracer);
    }

    public static AgentSession open(Setup setup, LlmFactory llms) throws IOException {
        Config config = setup.config();
        Path home = setup.home();
        var workspace = new Workspace(setup.workspace());
        var store = new SessionStore(home);
        String id = setup.unattended() != null ? setup.unattended().sessionId()
                : setup.resume() != null ? setup.resume()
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
            if (event instanceof AgentEvent.SubagentCallFinished(Usage usage)) opened.get().count(usage);
            setup.events().emit(event);
        };
        var tracer = new FileTracer(home.resolve("traces").resolve(id + ".jsonl"), setup.steps());
        LlmClient llm = llms.connect(config.models().main(), tracer);
        Unattended unattended = setup.unattended();
        // A copy of the project has the rules of the project.
        Path project = unattended == null ? workspace.root() : unattended.project().toRealPath();
        List<Rule> allow = new ArrayList<>(setup.allow());
        if (unattended != null) {
            for (String tool : unattended.mcpTools()) allow.add(Rule.parse(Rule.Effect.ALLOW, tool));
        }
        var rules = new RuleStore(home.resolve("projects").resolve(folderName(project)).resolve("permissions.json"),
                allow, unattended == null);
        var permissions = new PermissionGate(new RulePermissionEngine(), rules, setup.approver(), setup.mode());
        var redactor = new Redactor(Arrays.asList(
                System.getenv("ANTHROPIC_API_KEY"), System.getenv("ANTHROPIC_AUTH_TOKEN")));

        UserSettings user = UserSettings.load(home);
        Optional<Shell> shell = Shell.findBash().map(Shell::new);
        var hooks = unattended != null && !unattended.userHooks()
                ? Hooks.NONE
                : new Hooks(user.hooks(), shell.orElse(null), workspace.root(), redactor);
        Optional<CommandRunner> commands = unattended == null
                ? shell.map(bash -> bash)
                : Optional.of(unattended.commands());
        var skills = Skills.load(workspace, home, redactor);
        var instructions = new ProjectInstructions(workspace, redactor, skills);

        ProjectFiles detected = ProjectFiles.detect(workspace);
        ProjectFiles files = unattended == null ? detected : detected.withoutGit();
        var readLog = new ReadLog();
        var checkpoints = new Checkpoints(workspace, sessionFolder, transcript);
        var changes = new FileChanges(workspace, readLog, checkpoints);
        var todos = new TodoList(items -> {
            transcript.write(new SessionEvent.TodosChanged(items));
            if (opened.get() != null) events.emit(new AgentEvent.TodosChanged(items)); // not while loading old ones
        });

        List<Tool> tools = new ArrayList<>(List.of(
                new ReadTool(workspace, readLog), 
                new GlobTool(workspace, files), 
                new GrepTool(workspace, files),
                new EditTool(changes), 
                new WriteTool(changes)));
        if (config.features().taskList()) tools.add(new TodoWriteTool(todos));
        commands.ifPresentOrElse(
                runner -> tools.add(new BashTool(workspace, runner)),
                () -> System.err.println("No bash found, so the agent cannot run commands. On Windows, install Git, "
                        + "or set AGENT_BASH."));
        if (!skills.isEmpty()) tools.add(new SkillTool(skills));
        var helper = new Helper(config, workspace, files, llms.connect(config.models().small(), tracer.forAgent("helper")),
                permissions, hooks, redactor, instructions, events, tracer.forAgent("helper"));
        tools.add(new AgentTool(helper::newLoop, instructions));
        var mcp = unattended == null
                ? McpConnections.open(user.mcpServers())
                : McpConnections.open(user.mcpServers(), unattended.mcpTools());
        tools.addAll(mcp.tools());
        var registry = new ToolRegistry(tools, config.features().toolDescriptions());
        var executor = new ToolExecutor(
                registry, permissions, hooks, events, redactor, tracer, config.maxToolResultChars(),
                config.features().helpfulErrors());

        String system = SystemPrompt.build(workspace, config.features().taskList(), !skills.isEmpty());
        var reminders = new Reminders(workspace, permissions::mode, readLog, todos, Clock.systemDefaultZone());
        var context = new ContextBuilder(system, registry.specs(), reminders);
        var compactor = new Compactor(llm, context, instructions, todos, config.context(), events, tracer);
        var loop = new AgentLoop(llm, context, compactor, executor, config.limits(), hooks, events);
        var session = new AgentSession(id, new AgentSession.Parts(loop, compactor, context, config.context(),
                permissions, checkpoints, readLog, todos, new UserMessageBuilder(workspace, redactor, instructions),
                transcript, mcp));
        String fingerprint = TextFiles.hash((config.models().main() + system + registry.specs())
                .getBytes(StandardCharsets.UTF_8));
        session.open(workspace.root().toString(), fingerprint);
        opened.set(session);
        return session;
    }

    /**
     * Everything a subagent is made of. It has its own conversation, its own memory of what it read, and only tools
     * that read. The tool that starts a subagent is not among them, so it cannot start another one.
     */
    private record Helper(
            Config config, Workspace workspace, ProjectFiles files, LlmClient llm, PermissionGate permissions,
            Hooks hooks, Redactor redactor, ProjectInstructions instructions, EventSink events, Tracer tracer) {

        AgentLoop newLoop() {
            var registry = new ToolRegistry(List.of(
                    new ReadTool(workspace, new ReadLog()), new GlobTool(workspace, files),
                    new GrepTool(workspace, files)), config.features().toolDescriptions());
            EventSink quiet = event -> {
                switch (event) {
                    case AgentEvent.ModelCallFinished(Usage usage) ->
                        events.emit(new AgentEvent.SubagentCallFinished(usage));
                    case AgentEvent.ToolStarted started -> events.emit(new AgentEvent.ToolStarted(
                            started.callId(), started.tool(), "(helper) " + started.title(), started.input()));
                    case AgentEvent.ToolFinished finished -> events.emit(finished);
                    default -> {} // its text is meant for the main agent
                }
            };
            var executor = new ToolExecutor(registry, permissions, hooks, quiet, redactor, tracer,
                    config.maxToolResultChars(), config.features().helpfulErrors());
            var context = new ContextBuilder(SystemPrompt.forSubagent(workspace), registry.specs(), null);
            var compactor = new Compactor(llm, context, instructions, new TodoList(items -> {}), config.context(),
                    quiet, tracer);
            // Stop hooks are for the end of the whole job, not for the end of a search.
            return new AgentLoop(llm, context, compactor, executor, config.subagentLimits(), Hooks.NONE, quiet);
        }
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
    private static String folderName(Path project) {
        String hash = TextFiles.hash(project.toString().getBytes(StandardCharsets.UTF_8)).substring(0, 12);
        return project.getFileName() + "-" + hash;
    }
}
