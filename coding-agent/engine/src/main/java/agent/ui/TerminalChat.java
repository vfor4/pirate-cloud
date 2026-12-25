package agent.ui;

import agent.loop.CancelToken;
import agent.loop.TurnEnd;
import agent.loop.TurnResult;
import agent.permission.ApprovalRequest;
import agent.permission.Approver;
import agent.permission.Mode;
import agent.session.AgentSession;
import agent.session.Checkpoints;
import agent.tools.Preview;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * The chat in the terminal. One thread only reads the keyboard, the other one runs the turns. With a single thread,
 * nobody would notice a stop or an answer to a question while the agent works.
 */
public final class TerminalChat implements Approver {

    private static final String HELP = """
            Type a request. Press Enter on an empty line to stop the agent.
              /mode [default|acceptEdits|plan]   show or change what needs your approval
              /rewind [number]                   list your requests, or go back to before one of them
              /exit""";

    private final PrintStream out;
    private final BufferedReader keyboard;
    private final BlockingQueue<Optional<String>> requests = new LinkedBlockingQueue<>(); // empty: end of input
    private final BlockingQueue<String> answers = new LinkedBlockingQueue<>();

    // Guarded by this
    private CancelToken running;
    private boolean asking;
    private boolean closed;

    public TerminalChat(PrintStream out, BufferedReader keyboard) {
        this.out = out;
        this.keyboard = keyboard;
    }

    // ---- keyboard thread ----

    private void readKeyboard() {
        try {
            for (String line; (line = keyboard.readLine()) != null; ) handle(line);
        } catch (IOException ignored) {
            // same as the end of the input
        }
        synchronized (this) {
            closed = true;
            if (asking && running != null) running.cancel(); // the answer will never come
        }
        requests.add(Optional.empty());
    }

    private synchronized void handle(String line) {
        if (line.isBlank()) {
            if (running != null) running.cancel();
        } else if (asking) {
            answers.add(line.strip());
        } else {
            requests.add(Optional.of(line.strip()));
        }
    }

    // ---- approvals ----

    @Override
    public Answer ask(ApprovalRequest request) throws InterruptedException {
        synchronized (this) {
            if (closed) return new Deny("Nobody is there to approve it");
            answers.clear();
            asking = true; // only lines typed from now on can be an answer
        }
        try {
            out.println("\n" + request.tool() + " needs your approval (" + TerminalUi.visible(request.why()) + ")");
            out.println(TerminalUi.visible(describe(request.preview())));
            while (true) {
                String always = request.alwaysRule() == null
                        ? ""
                        : "a = always in this project, ";
                out.print("Allow? y = yes, " + always + "n [reason] = no, empty line = stop: ");
                out.flush();
                String answer = answers.take();
                if (answer.equalsIgnoreCase("y")) return new AllowOnce();
                if (answer.equalsIgnoreCase("a") && request.alwaysRule() != null) return new AllowAlways();
                if (answer.equalsIgnoreCase("n")) return new Deny("");
                if (answer.toLowerCase().startsWith("n ")) return new Deny(answer.substring(2).strip());
                out.println("Please answer with one of these."); // never guess what a yes could be
            }
        } finally {
            synchronized (this) {
                asking = false;
            }
        }
    }

    private static String describe(Preview preview) {
        return switch (preview) {
            case Preview.Edit edit -> (edit.before() == null ? "New file " : "Change ") + edit.path() + "\n"
                    + DiffText.of(edit.before(), edit.after());
            case Preview.Command command -> "  " + command.command() + "\n  in " + command.folder();
            case Preview.Other other -> "  " + other.text();
        };
    }

    // ---- turns ----

    public void run(AgentSession session) {
        Thread.ofPlatform().daemon().start(this::readKeyboard);
        out.println(HELP);
        while (true) {
            out.print("\n" + (session.mode() == Mode.DEFAULT ? "" : session.mode() + " ") + "> ");
            out.flush();
            Optional<String> line;
            try {
                line = requests.take();
            } catch (InterruptedException e) {
                return;
            }
            if (line.isEmpty() || line.get().equals("/exit")) return;
            if (line.get().startsWith("/")) {
                command(session, line.get());
                continue;
            }
            var cancel = new CancelToken();
            setRunning(cancel);
            TurnResult result = session.runTurn(line.get(), cancel);
            setRunning(null);
            if (result.end() != TurnEnd.COMPLETED) out.println(TerminalUi.clean(result.text()));
        }
    }

    private synchronized void setRunning(CancelToken cancel) {
        running = cancel;
    }

    private void command(AgentSession session, String line) {
        String[] words = line.split("\\s+", 2);
        String argument = words.length > 1 ? words[1].strip() : "";
        try {
            switch (words[0]) {
                case "/mode" -> {
                    if (!argument.isEmpty()) session.setMode(Mode.parse(argument));
                    out.println("Mode: " + session.mode());
                }
                case "/rewind" -> rewind(session, argument);
                default -> out.println(HELP);
            }
        } catch (IllegalArgumentException | IOException e) {
            out.println(e.getMessage());
        }
    }

    private void rewind(AgentSession session, String argument) throws IOException {
        if (argument.isEmpty()) {
            List<String> requests = session.requests();
            for (int i = 0; i < requests.size(); i++) out.println((i + 1) + "  " + TerminalUi.clean(requests.get(i)));
            out.println("Use /rewind <number> to go back to before that request.");
            return;
        }
        if (!argument.matches("\\d{1,6}")) throw new IllegalArgumentException("Use a number, for example /rewind 2");
        Checkpoints.Restored result = session.rewind(Integer.parseInt(argument));
        out.println("Back to before request " + argument + ". Files restored: " + result.restored());
        if (!result.kept().isEmpty()) {
            out.println("NOT restored, because they were changed after the agent's edit: " + result.kept());
        }
        out.println("Changes made by commands are not undone.");
    }
}
