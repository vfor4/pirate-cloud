package agent.background;

import agent.loop.TurnResult;
import agent.permission.Rule;
import agent.tools.CommandRunner;
import agent.tools.GlobPattern;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * What you read before you look at the changes. Everything in here is measured by the harness, except the part that is
 * marked as the agent's own words.
 */
final class Report {

    private static final List<GlobPattern> TESTS = patterns("**/test/**", "**/tests/**", "**/__tests__/**",
            "**/*Test.*", "**/*Tests.*", "**/*IT.*", "**/*.test.*", "**/*.spec.*", "**/*_test.*", "**/test_*.*",
            "**/test.sh");

    /** Files that some program on your computer will execute, maybe as soon as you build or open the project. */
    private static final List<GlobPattern> EXECUTED = Stream.concat(
            Rule.BUILT_IN.stream().filter(rule -> rule.effect() == Rule.Effect.ASK).map(rule -> rule.pattern()),
            Stream.of("**/*.sh", "**/*.bat", "**/*.cmd", "**/*.ps1", "**/pom.xml", "**/*.gradle", "**/*.gradle.kts",
                    "**/buildSrc/**", "**/package.json", "**/Makefile", "**/Dockerfile", "**/.gitattributes", "**/AGENT.md",
                    "**/.agent/**")).map(pattern -> new GlobPattern(pattern, true)).toList();

    private static final int MAX_FILES = 100;
    private static final int MAX_OUTPUT = 3_000;

    private final StringBuilder text = new StringBuilder();

    private Report() {}

    private static List<GlobPattern> patterns(String... patterns) {
        return Stream.of(patterns).map(pattern -> new GlobPattern(pattern, true)).toList();
    }

    private static List<String> matching(List<GlobPattern> patterns, List<Git.Change> changes) {
        return changes.stream().map(Git.Change::path)
                .filter(path -> patterns.stream().anyMatch(pattern -> pattern.matches(path))).toList();
    }

    /**
     * @param problem why the agent did not finish by itself, or null
     * @param notCommitted what is missing on the branch, or null
     * @param turn null if the agent never answered
     * @param testCommand null if none is configured
     * @param test null if it was not run
     */
    record Facts(
            BackgroundTask task, String problem, String notCommitted, TurnResult turn, List<Git.Change> changes, String testCommand,
            CommandRunner.Result test, boolean userHadUncommittedWork, double costUsd, Duration time) {

        /** One line for the list and the notification. */
        String summary() {
            List<String> parts = new ArrayList<>();
            if (problem != null) parts.add(problem);
            if (notCommitted != null) parts.add("Not everything could be committed.");
            parts.add(changes.isEmpty() ? "Nothing was changed." : changes.size() + " files changed.");
            parts.add(testCommand == null ? "Not tested, no test command is set."
                    : test == null ? "The final test did not run."
                    : test.exitCode() == 0 ? "The tests pass." : "THE TESTS FAIL.");
            List<String> tests = matching(TESTS, changes);
            if (!tests.isEmpty()) parts.add("It changed " + tests.size() + " test files.");
            return String.join(" ", parts);
        }
    }

    static String of(Facts facts) {
        return new Report().write(facts);
    }

    private String write(Facts facts) {
        BackgroundTask task = facts.task();
        line("# Report: " + task.id());
        line("**" + facts.summary() + "**");
        section("What was asked");
        quote(task.text());

        section("What changed");
        if (facts.changes().isEmpty()) line("Nothing.");
        else {
            facts.changes().stream().limit(MAX_FILES).forEach(change -> bullet(code(change.path())
                    + (change.added() < 0 ? " (not text)" : " +" + change.added() + " -" + change.removed())));
            if (facts.changes().size() > MAX_FILES) bullet("and " + (facts.changes().size() - MAX_FILES) + " more");
            line("");
            line("The changes are on the branch " + code(task.branch()) + ". Nothing was merged or pushed.");
        }
        warn("**Test files were changed.** Check that they still test the right thing:",
                matching(TESTS, facts.changes()));
        warn("**These files can start programs on your computer.** Read them before you build or open the project:",
                matching(EXECUTED, facts.changes()));

        section("Tests");
        if (facts.testCommand() == null) {
            line("**Not tested.** No test command is set for this project, see `" + BackgroundSettings.FILE + "`.");
        } else if (facts.test() == null) {
            line("**The final test did not run.**");
        } else {
            CommandRunner.Result test = facts.test();
            line("The harness ran " + code(facts.testCommand()) + " in the container after the agent had finished: **"
                    + (test.timedOut() ? "stopped, it took too long" : test.exitCode() == 0 ? "passed"
                    : "failed with exit code " + test.exitCode()) + "**.");
            if (test.exitCode() != 0) quote(end(test.output()));
        }

        section("What the agent says");
        line("Its own words. Nobody checked them.");
        quote(facts.turn() == null ? "(nothing)" : facts.turn().text());

        section("Unfinished or uncertain");
        List<String> open = new ArrayList<>();
        if (facts.problem() != null) open.add(facts.problem() + " The work may be incomplete.");
        if (facts.notCommitted() != null) quote(facts.notCommitted());
        if (facts.userHadUncommittedWork()) {
            open.add("You had changes that were not committed. The agent did not see them, it started from the last commit.");
        }
        if (task.starts() > 1) open.add("The program was restarted during the task, and the agent went on from there.");
        if (task.schedule() != null) open.add("Started by the schedule " + code(task.schedule()) + ".");
        if (open.isEmpty()) line("Nothing that the harness knows of.");
        open.forEach(this::bullet);

        section("Effort");
        line(String.format(Locale.US, "$%.4f, %s model calls by the main agent, %d minutes.", facts.costUsd(),
                facts.turn() == null ? "no" : facts.turn().steps(), facts.time().toMinutes()));
        return text.toString();
    }

    private void section(String title) {
        text.append("\n## ").append(title).append("\n\n");
    }

    private void line(String line) {
        text.append(line).append('\n');
    }

    private void bullet(String line) {
        line("- " + line);
    }

    private void warn(String title, List<String> files) {
        if (files.isEmpty()) return;
        line("");
        line(title);
        line("");
        files.stream().limit(MAX_FILES).forEach(file -> bullet(code(file)));
    }

    /**
     * Text from the model, a command or a file name stays plain text. As Markdown, it could show a picture from the
     * internet, and the address of that picture could carry your code outside.
     */
    private void quote(String content) {
        String fence = "```";
        while (content.contains(fence)) fence += "`";
        line(fence + "text");
        line(content.strip());
        line(fence);
    }

    private static String code(String content) {
        return "`" + content.replaceAll("[`\\p{Cntrl}]", "?") + "`";
    }

    private static String end(String output) {
        return output.length() <= MAX_OUTPUT ? output : "...\n" + output.substring(output.length() - MAX_OUTPUT);
    }
}
