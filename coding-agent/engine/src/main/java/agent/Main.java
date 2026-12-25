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
import agent.message.History;
import agent.permission.Workspace;
import agent.tools.GlobTool;
import agent.tools.GrepTool;
import agent.tools.ProjectFiles;
import agent.tools.ReadTool;
import agent.tools.ToolRegistry;
import agent.trace.FileTracer;
import agent.trace.Redactor;
import agent.ui.EventSink;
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
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;

/** Starts the agent in the terminal and connects the parts. */
public final class Main {

    private static final String HELP = """
            Usage: agent [options]
              -p "task"           do one task, print the answer and exit
              --workspace <dir>   the project to work on (default: current folder)
              --config <file>     JSON file that replaces some of the default settings
              --help
            Reads the API key from the environment variable ANTHROPIC_API_KEY.""";

    private record Options(Path workspace, Path config, String task, boolean help) {
        static Options parse(String[] args) {
            Path workspace = Path.of("");
            Path config = null;
            String task = null;
            var rest = Arrays.asList(args).iterator();
            while (rest.hasNext()) {
                String option = rest.next();
                switch (option) {
                    case "--help", "-h" -> {
                        return new Options(workspace, config, task, true);
                    }
                    case "-p", "--workspace", "--config" -> {
                        if (!rest.hasNext()) throw new IllegalArgumentException(option + " needs a value");
                        String value = rest.next();
                        if (option.equals("-p")) task = value;
                        else if (option.equals("--config")) config = Path.of(value);
                        else workspace = Path.of(value);
                    }
                    default -> throw new IllegalArgumentException("Unknown option " + option);
                }
            }
            if (task != null && task.isBlank()) throw new IllegalArgumentException("The task is empty");
            return new Options(workspace, config, task, false);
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
        Path trace = Path.of(System.getProperty("user.home"), ".coding-agent", "traces",
                LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")) + ".jsonl");
        AgentLoop loop = connect(Config.load(options.config()), workspace, trace,
                new TerminalUi(out, err, !oneShot));
        err.println("Workspace: " + workspace.root() + "\nTrace: " + trace);

        if (oneShot) {
            TurnResult result = loop.runTurn(new History(), options.task(), new CancelToken());
            (result.end() == TurnEnd.COMPLETED ? out : err).println(TerminalUi.clean(result.text()));
            return result.end() == TurnEnd.COMPLETED ? 0 : 1;
        }
        chat(loop, out, new BufferedReader(new InputStreamReader(System.in, charset)));
        return 0;
    }

    /** Builds the whole agent. Also used by the live test. */
    static AgentLoop connect(Config config, Workspace workspace, Path trace, EventSink events)
            throws IOException {
        var tracer = new FileTracer(trace);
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
        var registry = new ToolRegistry(List.of(
                new ReadTool(workspace), new GlobTool(workspace, files), new GrepTool(workspace, files)));
        var redactor = new Redactor(Arrays.asList(
                System.getenv("ANTHROPIC_API_KEY"), System.getenv("ANTHROPIC_AUTH_TOKEN")));
        var executor = new ToolExecutor(registry, events, redactor, tracer, config.maxToolResultChars());

        String system = SystemPrompt.build(workspace);
        return new AgentLoop(llm, history -> new LlmRequest(system, registry.specs(), history.messages()),
                executor, config.limits(), events);
    }

    /**
     * Two threads: one only reads the keyboard, this one runs the turns. With a single thread nobody would notice
     * the stop key while the agent works.
     */
    private static void chat(AgentLoop loop, PrintStream out, BufferedReader keyboard) {
        BlockingQueue<Optional<String>> input = new LinkedBlockingQueue<>(); // empty means: end of input
        var running = new AtomicReference<CancelToken>();
        Thread.ofPlatform().daemon().start(() -> {
            try {
                for (String line; (line = keyboard.readLine()) != null; ) {
                    CancelToken turn = running.get();
                    if (!line.isBlank()) input.add(Optional.of(line));
                    else if (turn != null) turn.cancel();
                }
            } catch (IOException ignored) {
                // same as the end of the input
            }
            input.add(Optional.empty());
        });

        out.println("Type a question. Press Enter on an empty line to stop the agent. /exit quits.");
        var history = new History();
        while (true) {
            out.print("\n> ");
            out.flush();
            Optional<String> line;
            try {
                line = input.take();
            } catch (InterruptedException e) {
                return;
            }
            if (line.isEmpty() || line.get().strip().equals("/exit")) return;
            var cancel = new CancelToken();
            running.set(cancel);
            TurnResult result = loop.runTurn(history, line.get(), cancel);
            running.set(null);
            if (result.end() != TurnEnd.COMPLETED) out.println(result.text());
        }
    }
}
