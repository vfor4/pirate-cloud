package agent.hooks;

import agent.config.UserSettings.Hook;
import agent.config.UserSettings.HookSettings;
import agent.loop.CancelToken;
import agent.tools.Shell;
import agent.trace.Redactor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Your own scripts at three points of the agent's work. Each one gets JSON on stdin and answers with its exit code: 0
 * is fine, 2 is an objection, and what it printed is the reason. The model reads that reason.
 *
 * <p>A hook can only say no. It can never allow something, so the permission check stays the one place that does.
 */
public final class Hooks {

    public static final Hooks NONE = new Hooks(new HookSettings(null, null, null), null, null, new Redactor(List.of()));

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int OBJECTION = 2;
    private static final int MAX_CHARS = 5_000;

    private record Answer(int exitCode, String text) {}

    private final HookSettings settings;
    private final Shell shell;
    private final Path folder;
    private final Redactor redactor;

    /** @param shell may only be null if there are no hooks */
    public Hooks(HookSettings settings, Shell shell, Path folder, Redactor redactor) {
        if (shell == null && !settings.isEmpty()) throw new IllegalArgumentException("Hooks need bash");
        this.settings = settings;
        this.shell = shell;
        this.folder = folder;
        this.redactor = redactor;
    }

    /**
     * The reason why this call must not run, or empty. A hook that crashes also blocks the call: if a guard is broken,
     * the door stays closed.
     */
    public Optional<String> beforeTool(String tool, JsonNode input) throws InterruptedException {
        for (Hook hook : settings.beforeTool()) {
            if (!hook.isFor(tool)) continue;
            Answer answer = run(hook, event("beforeTool", tool, input));
            if (answer.exitCode() == OBJECTION) return Optional.of(answer.text());
            if (answer.exitCode() != 0) return Optional.of("the hook itself failed, tell the user. " + answer.text());
        }
        return Optional.empty();
    }

    /** What the model should know about the call that just ended, or empty. The call itself cannot be undone. */
    public Optional<String> afterTool(String tool, JsonNode input, String result, boolean failed)
            throws InterruptedException {
        List<String> notes = new ArrayList<>();
        for (Hook hook : settings.afterTool()) {
            if (!hook.isFor(tool)) continue;
            Answer answer = run(hook, event("afterTool", tool, input).put("result", result).put("failed", failed));
            if (answer.exitCode() != 0) notes.add(answer.text());
        }
        return notes.isEmpty() ? Optional.empty() : Optional.of(String.join("\n", notes));
    }

    /**
     * The reason why the agent should go on instead of ending its turn, or empty. Here a broken hook counts as "fine",
     * because sending the agent back to work for no reason costs money.
     */
    public Optional<String> onStop(String answer, CancelToken cancel) {
        Thread turn = Thread.currentThread();
        try (var ignored = cancel.onCancel(turn::interrupt)) {
            for (Hook hook : settings.stop()) {
                Answer verdict = run(hook, JSON.createObjectNode().put("event", "stop").put("answer", answer));
                if (verdict.exitCode() == OBJECTION) return Optional.of(verdict.text());
                if (verdict.exitCode() != 0) System.err.println("A stop hook failed: " + verdict.text());
            }
        } catch (InterruptedException e) {
            // The user stopped the turn. The loop checks that next.
        } finally {
            if (cancel.isCancelled()) Thread.interrupted(); // the flag has done its job and must not hit later code
        }
        return Optional.empty();
    }

    private static ObjectNode event(String event, String tool, JsonNode input) {
        return JSON.createObjectNode().put("event", event).put("tool", tool).set("input", input);
    }

    private Answer run(Hook hook, ObjectNode event) throws InterruptedException {
        event.put("workspace", folder.toString());
        try {
            Shell.Result result = shell.run(hook.command(), event.toString(), folder,
                    Duration.ofSeconds(hook.timeoutSeconds()));
            if (result.timedOut()) return new Answer(-1, "It took longer than " + hook.timeoutSeconds() + " seconds.");
            String text = redactor.redact(result.output()).strip();
            if (text.length() > MAX_CHARS) text = text.substring(0, MAX_CHARS) + "\n(cut)";
            return new Answer(result.exitCode(), text.isEmpty() ? "(it gave no reason)" : text);
        } catch (IOException e) {
            return new Answer(-1, "It could not be started: " + e.getMessage());
        }
    }
}
