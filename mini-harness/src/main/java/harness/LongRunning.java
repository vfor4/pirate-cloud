package harness;

import java.io.IOException;
import java.nio.file.*;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The long-running pattern: work that is too big for one context window.
 * Every session starts with an empty history. The files on disk carry the state between sessions.
 */
class LongRunning {
    static final String FEATURES = ".harness/features.json";
    private static final Pattern TODO = Pattern.compile("\"passes\"\\s*:\\s*false");

    static String run(Path root, String goal, int maxSessions, Supplier<Agent> newAgent) throws IOException {
        Path features = root.resolve(FEATURES);
        if (!Files.exists(features)) {
            System.out.println("== initializer session ==");
            System.out.println(newAgent.get().run("""
                    Goal: %s
                    Do not build anything yet. Create two files:
                    1. %s: a JSON array of 2 to 6 small features that together reach the goal. Each has \
                    "description", "steps" (how to verify it) and "passes": false.
                    2. .harness/progress.md: the goal, and how to run and test the project.""".formatted(goal, FEATURES)));
            if (!Files.exists(features)) return "The initializer did not create " + FEATURES;
        }
        for (int session = 1; session <= maxSessions && remaining(features) > 0; session++) {
            System.out.println("== session " + session + ", " + remaining(features) + " feature(s) left ==");
            System.out.println(newAgent.get().run("""
                    Continue a long project. Read .harness/progress.md and %s first.
                    Pick ONE feature with "passes": false, build it, and verify it by following its steps.
                    Only if that works, change its "passes" to true. Never delete or reword a feature.
                    Then add a short note to .harness/progress.md for the next session.""".formatted(FEATURES)));
        }
        long left = remaining(features);
        return left == 0 ? "All features pass." : left + " feature(s) left. Run the same command to continue.";
    }

    private static long remaining(Path features) throws IOException {
        return TODO.matcher(Files.readString(features)).results().count();
    }
}
