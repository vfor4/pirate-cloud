package agent;

import agent.config.Config;
import agent.loop.CancelToken;
import agent.loop.TurnEnd;
import agent.loop.TurnResult;
import agent.permission.Approver;
import agent.permission.Mode;
import agent.permission.Rule;
import agent.permission.Workspace;
import agent.protocol.ProtocolServer;
import agent.session.AgentSession;
import agent.session.SessionStore;
import agent.trace.FileTracer;
import agent.ui.TerminalChat;
import agent.ui.TerminalUi;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Starts the agent in the terminal and connects the parts. */
public final class Main {

    private static final String HELP = """
            Usage: agent [options]
              -p "task"           do one task, print the answer and exit
              --workspace <dir>   the project to work on (default: current folder)
              --resume <id>       go on with an old session, see /resume in the chat
              --mode <mode>       default (ask before edits and commands), acceptEdits or plan (read only)
              --allow <rule>      allow something for this run, for example "Bash(gradlew test)" or "Edit(src/**)"
              --config <file>     JSON file that replaces some of the default settings
              --protocol          talk JSON over stdin and stdout, for the VS Code extension
              --help
            Background tasks. They work on a copy of the project, with their commands in a Docker container.
              --background "task" put a task for the project into the queue
              --run-tasks         work on the queue and the schedules until you press Ctrl+C
              --tasks             list all tasks
              --cancel-task <id>  stop a task
              --discard-task <id> delete the branch and the working copy of a task, asks first
              --tasks-protocol    like --run-tasks, but talks JSON, for the VS Code extension
            Reads the API key from the environment variable ANTHROPIC_API_KEY.""";

    private record Options(Path workspace, Path config, String task, Mode mode, List<Rule> allow, String resume, boolean help) {
        static Options parse(String[] args) {
            Path workspace = Path.of("");
            Path config = null;
            String task = null;
            Mode mode = Mode.DEFAULT;
            List<Rule> allow = new ArrayList<>();
            String resume = null;
            var rest = Arrays.asList(args).iterator();
            while (rest.hasNext()) {
                String option = rest.next();
                switch (option) {
                    case "--help", "-h" -> {
                        return new Options(workspace, config, task, mode, allow, resume, true);
                    }
                    case "-p", "--workspace", "--config", "--mode", "--allow", "--resume" -> {
                        if (!rest.hasNext()) throw new IllegalArgumentException(option + " needs a value");
                        String value = rest.next();
                        switch (option) {
                            case "-p" -> task = value;
                            case "--resume" -> resume = value;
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
            return new Options(workspace, config, task, mode, allow, resume, false);
        }
    }

    public static void main(String[] args) {
        // Without a console the output goes to a file or another program, and those expect UTF-8.
        Charset charset = System.console() == null ? StandardCharsets.UTF_8 : System.console().charset();
        var protocolOut = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        var out = new PrintStream(System.out, true, charset);
        var err = new PrintStream(System.err, true, charset);
        int exitCode;
        try {
            if (List.of(args).equals(List.of("--protocol"))) {
                // One stray println in any library would break the protocol, so stdout is only for us.
                System.setOut(err);
                var requests = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                new ProtocolServer(requests, protocolOut, AgentFactory::open).run();
                System.exit(0);
            }
            exitCode = TaskCommands.isOne(args)
                    ? new TaskCommands(AgentFactory.defaultHome(), out, err).run(args, protocolOut, charset)
                    : run(Options.parse(args), out, err, charset);
        } catch (InterruptedException e) {
            exitCode = 1;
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
        var chat = new TerminalChat(out, new BufferedReader(new InputStreamReader(System.in, charset)),
                task -> TaskCommands.add(AgentFactory.defaultHome(), options.workspace().toRealPath(), task));
        Config config = Config.load(options.config());
        Mode mode = options.mode();
        String resume = options.resume();
        err.println("Workspace: " + options.workspace().toRealPath());
        while (true) {
            var setup = new AgentFactory.Setup(config, options.workspace(), AgentFactory.defaultHome(), mode,
                    options.allow(), oneShot ? Approver.NOBODY : chat, new TerminalUi(out, err, !oneShot),
                    FileTracer.Listener.NONE, resume);
            try (AgentSession session = AgentFactory.open(setup)) {
                if (oneShot) {
                    TurnResult result = session.runTurn(options.task(), new CancelToken());
                    (result.end() == TurnEnd.COMPLETED ? out : err).println(TerminalUi.clean(result.text()));
                    return result.end() == TurnEnd.COMPLETED ? 0 : 1;
                }
                resume = chat.run(session, new SessionStore(AgentFactory.defaultHome()).list(
                        options.workspace().toRealPath()));
                if (resume == null) return 0;
                mode = session.mode();
            }
        }
    }
}
