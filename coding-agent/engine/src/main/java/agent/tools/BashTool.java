package agent.tools;

import agent.loop.CancelToken;
import agent.permission.Workspace;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.time.Duration;

public final class BashTool implements Tool {

    private static final int DEFAULT_SECONDS = 120;
    private static final int MAX_SECONDS = 600;

    private static final String DESCRIPTION = """
            Runs a command in bash and returns its output and exit code.

            Use it to build, to run tests and for git. Do not use it to read, search or change files: Read, Glob, \
            Grep, Edit and Write are safer and need fewer questions to the user.

            Good to know
            - Every call starts in the workspace folder with a fresh shell. A cd or a variable is gone in the next call.
            - The user usually has to approve a command, so use few, clear commands. Do not hide several steps in \
            one line.
            - Nobody can type into the command. Use options such as --yes for programs that ask questions.
            - Programs left running in the background are stopped when the command ends.
            %s
            - Time limit: %d seconds, up to %d with timeoutSeconds. Long output is cut in the middle.""";
    private static final String SCHEMA = """
            {"type": "object", "required": ["command"], "additionalProperties": false, "properties": {
              "command": {"type": "string", "description": "The bash command"},
              "timeoutSeconds": {"type": "integer", "description": "Time limit in seconds. Default: 120"}}}""";

    private final Workspace workspace;
    private final CommandRunner commands;
    private final ToolSpec spec;

    public BashTool(Workspace workspace, CommandRunner commands) {
        this.workspace = workspace;
        this.commands = commands;
        this.spec = ToolSpec.of("Bash", DESCRIPTION.formatted(commands.describe(), DEFAULT_SECONDS, MAX_SECONDS), SCHEMA);
    }

    @Override
    public ToolSpec spec() {
        return spec;
    }

    @Override
    public Access access() {
        return Access.EXECUTE;
    }

    @Override
    public Proposal propose(JsonNode input) throws IOException {
        String command = command(input);
        if (command.isBlank()) throw new IOException("The command is empty.");
        return new Proposal(command, command, new Preview.Command(command, workspace.root().toString()));
    }

    @Override
    public ToolOutcome run(JsonNode input, CancelToken cancel) throws IOException, InterruptedException {
        int seconds = Math.clamp(input.path("timeoutSeconds").asInt(DEFAULT_SECONDS), 1, MAX_SECONDS);
        CommandRunner.Result result = commands.run(command(input), workspace.root(), Duration.ofSeconds(seconds));
        if (result.timedOut()) {
            return ToolOutcome.error(result.output() + "\n[Stopped after " + seconds + " seconds. The output above is "
                    + "not complete. Use a longer timeoutSeconds only if the command was still making progress.]");
        }
        if (result.exitCode() != 0) {
            return ToolOutcome.error(result.output() + "\n[Exit code " + result.exitCode() + "]");
        }
        return ToolOutcome.ok(result.output());
    }

    private static String command(JsonNode input) {
        return input.get("command").asText().strip();
    }
}
