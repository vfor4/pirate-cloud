package agent;

import agent.config.Config;
import agent.context.SystemPrompt;
import agent.llm.AnthropicLlmClient;
import agent.llm.LlmRequest;
import agent.llm.PriceTable;
import agent.llm.RetryPolicy;
import agent.loop.AgentLoop;
import agent.loop.CancelToken;
import agent.loop.ToolExecutor;
import agent.loop.TurnEnd;
import agent.loop.TurnResult;
import agent.permission.Approver;
import agent.permission.Mode;
import agent.permission.PermissionGate;
import agent.permission.Rule;
import agent.permission.RulePermissionEngine;
import agent.permission.RuleStore;
import agent.permission.Workspace;
import agent.session.AgentSession;
import agent.session.Checkpoints;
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
import agent.ui.TerminalChat;
import agent.ui.TerminalUi;
import com.anthropic.client.AnthropicClientAsync;
import com.anthropic.client.okhttp.AnthropicOkHttpClientAsync;
import com.anthropic.core.Timeout;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Starts the agent in the terminal and connects the parts. */
public final class Main {

    private static final String HELP = """
            Usage: agent [options]
              -p "task"           do one task, print the answer and exit
              --workspace <dir>   the project to work on (default: current folder)
              --mode <mode>       default (ask before edits and commands), acceptEdits or plan (read only)
              --allow <rule>      allow something for this run, for example "Bash(gradlew test)" or "Edit(src/**)"
              --config <file>     JSON file that replaces some of the default settings
              --help
            Reads the API key from the environment variable ANTHROPIC_API_KEY.""";

    private record Options(Path workspace, Path config, String task, Mode mode, List<Rule> allow, boolean help) {
        static Options parse(String[] args) {
            Path workspace = Path.of("");
            Path config = null;
            String task = null;
            Mode mode = Mode.DEFAULT;
            List<Rule> allow = new ArrayList<>();
            var rest = Arrays.asList(args).iterator();
            while (rest.hasNext()) {
                String option = rest.next();
                switch (option) {
                    case "--help", "-h" -> {
                        return new Options(workspace, config, task, mode, allow, true);
                    }
                    case "-p", "--workspace", "--config", "--mode", "--allow" -> {
                        if (!rest.hasNext()) throw new IllegalArgumentException(option + " needs a value");
                        String value = rest.next();
                        switch (option) {
                            case "-p" -> task = value;
                            case "--config" -> config = Path.of(value);
                            case "--mode" -> mode = Mode.parse(value);
                            case "--allow" -> allow.add(Rule.parse(Rule.Effect.ALLOW, value));
                            default -> workspace = Path.of(value);
                        }
                    }
                    default -> throw new IllegalArgumentException("Unknown option " + option);
                }
            }
            if (task != null && task.isBlank()) throw new IllegalArgumentException("The task is empty");
            return new Options(workspace, config, task, mode, allow, false);
        }
    }

    public static void main(String[] args) {
        // Without a console the output goes to a file or another program, and those expect UTF-8.
        Charset charset = System.console() == null ? StandardCharsets.UTF_8 : System.console().charset();
        var out = new PrintStream(System.out, true, charset);
        var err = new PrintStream(System.err, true, charset);
        int exitCode;
        try {
            exitCode = run(Options.parse(args), out, err, charset);
        } catch (IOException | IllegalArgumentException e) {
            String reason = e instanceof NoSuchFileException ? "Not found: " + e.getMessage() : e.getMessage();
            err.println("Error: " + reason + "\nUse --help to see the options.");
            exitCode = 2;
        }
        System.exit(exitCode); // the SDK's threads would keep the program alive for a while
    }

    private static int run(Options options, PrintStream out, PrintStream err, Charset charset) throws IOException {
        if (options.help()) {
            out.println(HELP);
            return 0;
        }
        boolean oneShot = options.task() != null;
        Workspace workspace = new Workspace(options.workspace());
        Path home = Path.of(System.getProperty("user.home"), ".coding-agent");
        String sessionId = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"));
        var chat = new TerminalChat(out, new BufferedReader(new InputStreamReader(System.in, charset)));
        var rules = new RuleStore(home.resolve("projects").resolve(folderName(workspace)).resolve("permissions.json"),
                options.allow());
        var permissions = new PermissionGate(
                new RulePermissionEngine(), rules, oneShot ? Approver.NOBODY : chat, options.mode());
        AgentSession session = connect(Config.load(options.config()), workspace, home, sessionId, permissions,
                new TerminalUi(out, err, !oneShot));
        err.println("Workspace: " + workspace.root());

        if (oneShot) {
            TurnResult result = session.runTurn(options.task(), new CancelToken());
            (result.end() == TurnEnd.COMPLETED ? out : err).println(TerminalUi.clean(result.text()));
            return result.end() == TurnEnd.COMPLETED ? 0 : 1;
        }
        chat.run(session);
        return 0;
    }

    /** The project's name for people, plus a hash of its full path, because two projects can have the same name. */
    private static String folderName(Workspace workspace) {
        String hash = TextFiles.hash(workspace.root().toString().getBytes(StandardCharsets.UTF_8)).substring(0, 12);
        return workspace.root().getFileName() + "-" + hash;
    }

    /** Builds the whole agent. Also used by the live test. */
    static AgentSession connect(
            Config config, Workspace workspace, Path home, String sessionId, PermissionGate permissions,
            EventSink events) throws IOException {
        var tracer = new FileTracer(home.resolve("traces").resolve(sessionId + ".jsonl"));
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
        return new AgentSession(loop, permissions, checkpoints, readLog);
    }
}
