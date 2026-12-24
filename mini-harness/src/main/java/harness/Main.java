package harness;

import com.anthropic.errors.AnthropicException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.file.*;

public class Main {
    private static final BufferedReader IN = new BufferedReader(new InputStreamReader(System.in));
    private static final long COMPACT_AT =
            Long.parseLong(System.getenv().getOrDefault("HARNESS_COMPACT_AT", "100000"));
    private static final String HELP = """
            ./harness chat [workspace]             talk to the agent (default workspace: playground)
            ./harness long "<goal>" [workspace]    long-running pattern, one feature per session
            ./harness workflow <name> "<input>"    chain | route | parallel | vote | orchestrate | evaluate
            ./harness eval                         run the small benchmark""";

    public static void main(String[] args) throws Exception {
        String mode = args.length == 0 ? "chat" : args[0];
        int needed = switch (mode) { case "chat", "eval" -> 0; case "long" -> 2; case "workflow" -> 3; default -> Integer.MAX_VALUE; };
        if (args.length < needed) {
            System.out.println(HELP);
            return;
        }
        Llm llm = Llm.fromEnv();
        try {
            switch (mode) {
                case "chat" -> chat(llm, workspace(args, 1));
                case "long" -> {
                    Path root = workspace(args, 2);
                    System.out.println(LongRunning.run(root, args[1], 10, () -> newAgent(llm, root, Main::askUser)));
                }
                case "workflow" -> System.out.println(new Workflows(llm).run(args[1], args[2]));
                case "eval" -> Eval.run(llm);
            }
        } finally {
            System.out.println("[" + llm.usage() + "]");
        }
    }

    /** Wires the parts together: model + system prompt + tools + a subagent with a fresh context. */
    static Agent newAgent(Llm llm, Path root, Tools.Approver approver) {
        try {
            Tools tools = Tools.full(root, approver, task -> {
                try {
                    return new Agent(llm, Prompt.SUBAGENT, Tools.readOnly(root), COMPACT_AT).run(task);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            return new Agent(llm, Prompt.build(root), tools, COMPACT_AT);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void chat(Llm llm, Path root) throws IOException {
        Agent agent = newAgent(llm, root, Main::askUser);
        System.out.println("Workspace: " + root + "\nCommands: /clear  /exit");
        while (true) {
            System.out.print("\nyou> ");
            String line = IN.readLine();
            if (line == null || line.equals("/exit")) return;
            if (line.isBlank()) continue;
            if (line.equals("/clear")) {
                agent = newAgent(llm, root, Main::askUser); // also reloads memory
                continue;
            }
            try {
                System.out.println("\nagent> " + agent.run(line));
            } catch (AnthropicException e) {
                System.out.println("[API error] " + e.getMessage());
            }
            System.out.println("[" + llm.usage() + "]");
        }
    }

    /** Human in the loop: show exactly what will happen. Anything but "y" means no. */
    private static boolean askUser(String tool, String details) {
        System.out.print("\n--- " + tool + " ---\n" + details + "\nAllow? [y/N] ");
        try {
            return "y".equalsIgnoreCase(IN.readLine());
        } catch (IOException e) {
            return false;
        }
    }

    private static Path workspace(String[] args, int index) throws IOException {
        return Path.of(args.length > index ? args[index] : "playground").toRealPath();
    }
}
