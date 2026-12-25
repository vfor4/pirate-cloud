package agent.background;

import agent.tools.ToolStatus;
import agent.ui.AgentEvent;
import agent.ui.EventSink;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Notices when an agent goes round in circles: it changes something, runs the tests, and they fail in exactly the same
 * way as before. The loop only notices identical calls in a row, but here there is an edit between them.
 */
final class ProgressWatch implements EventSink {

    private final int maxSameFailure;
    private final Consumer<String> onStuck;
    private final Map<String, String> running = new HashMap<>();
    private final Map<String, Integer> failures = new HashMap<>();

    ProgressWatch(int maxSameFailure, Consumer<String> onStuck) {
        this.maxSameFailure = maxSameFailure;
        this.onStuck = onStuck;
    }

    @Override
    public synchronized void emit(AgentEvent event) {
        switch (event) {
            case AgentEvent.ToolStarted started when started.tool().equals("Bash") ->
                running.put(started.callId(), started.input().path("command").asText());
            case AgentEvent.ToolFinished finished when finished.tool().equals("Bash") -> {
                String command = running.remove(finished.callId());
                if (command == null || finished.status() != ToolStatus.ERROR) return;
                int count = failures.merge(command + "\n" + withoutTimes(finished.text()), 1, Integer::sum);
                if (count >= maxSameFailure) {
                    onStuck.accept("No progress: \"" + command + "\" failed in the same way " + count + " times.");
                }
            }
            default -> {}
        }
    }

    /** Durations, clock times and object addresses differ in every run and say nothing about the failure. */
    private static String withoutTimes(String output) {
        return output.replaceAll("\\d+([.,]\\d+)?\\s?(ms|s|sec|secs|seconds|min)\\b", "#")
                .replaceAll("\\d{1,2}:\\d{2}(:\\d{2}([.,]\\d+)?)?", "#")
                .replaceAll("@[0-9a-f]{4,}", "@#");
    }
}
