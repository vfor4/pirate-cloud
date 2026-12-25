package agent.evals;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.ToDoubleFunction;

/** The results as Markdown tables. */
final class Report {

    static final String BASELINE = "baseline";

    private Report() {}

    static String of(List<RunResult> results) {
        Set<String> variants = new LinkedHashSet<>();
        if (results.stream().anyMatch(result -> result.variant().equals(BASELINE))) variants.add(BASELINE);
        results.stream().map(RunResult::variant).sorted().forEach(variants::add);
        Set<String> tasks = new TreeSet<>(results.stream().map(RunResult::task).toList());

        var text = new StringBuilder("## Results\n\n| Variant | Passed | Probably between | Steps | Time | Cost per run "
                + "| From cache | Wrong calls |\n|---|---|---|---|---|---|---|---|\n");
        for (String variant : variants) {
            List<RunResult> runs = of(results, variant);
            int passed = (int) runs.stream().filter(RunResult::passed).count();
            Stats.Interval rate = Stats.passRate(passed, runs.size());
            text.append(format("| %s | %d of %d | %.0f%% and %.0f%% | %.1f | %.0f s | $%.4f | %.0f%% | %.1f |\n", variant,
                    passed, runs.size(), 100 * rate.low(), 100 * rate.high(), average(runs, RunResult::steps),
                    average(runs, RunResult::seconds), average(runs, RunResult::costUsd),
                    100 * average(runs, RunResult::cacheHitRate), average(runs, RunResult::failedCalls)));
        }

        if (variants.contains(BASELINE) && variants.size() > 1) {
            text.append("\n## Compared with the baseline, task by task\n\nIn brackets: where the true difference "
                    + "probably is. If that range includes 0, the difference may be luck.\n\n"
                    + "| Variant | Pass rate, points | Steps | Cost per run | Verdict |\n|---|---|---|---|---|\n");
            for (String variant : variants) {
                if (variant.equals(BASELINE)) continue;
                var pass = differences(results, variant, tasks, result -> result.passed() ? 100 : 0);
                var steps = differences(results, variant, tasks, RunResult::steps);
                var cost = differences(results, variant, tasks, RunResult::costUsd);
                text.append(format("| %s | %s | %s | %s | %s |\n", variant, cell(pass, "%+.0f"), cell(steps, "%+.1f"),
                        cell(cost, "%+.4f"), verdict(pass, steps, cost)));
            }
        }

        text.append("\n## Passed runs per task\n\n| Task | ").append(String.join(" | ", variants)).append(" |\n|---")
                .append("|---".repeat(variants.size())).append("|\n");
        for (String task : tasks) {
            text.append("| ").append(task);
            for (String variant : variants) {
                List<RunResult> runs = of(results, variant).stream().filter(run -> run.task().equals(task)).toList();
                text.append(format(" | %d of %d", runs.stream().filter(RunResult::passed).count(), runs.size()));
            }
            text.append(" |\n");
        }
        return text.append(format("\nTotal cost: $%.2f\n", results.stream().mapToDouble(RunResult::costUsd).sum()))
                .toString();
    }

    private static String verdict(Map<String, Double> pass, Map<String, Double> steps, Map<String, Double> cost) {
        if (Stats.difference(pass).excludesZero()) return mean(pass) < 0 ? "clearly solves less" : "clearly solves more";
        if (Stats.difference(cost).excludesZero()) return mean(cost) > 0 ? "clearly more expensive" : "clearly cheaper";
        if (Stats.difference(steps).excludesZero()) return mean(steps) > 0 ? "clearly more steps" : "clearly fewer steps";
        return "no clear difference";
    }

    /** Only tasks that both variants have run. */
    private static Map<String, Double> differences(
            List<RunResult> results, String variant, Set<String> tasks, ToDoubleFunction<RunResult> value) {
        Map<String, Double> differences = new LinkedHashMap<>();
        for (String task : tasks) {
            var mine = of(results, variant).stream().filter(run -> run.task().equals(task)).toList();
            var base = of(results, BASELINE).stream().filter(run -> run.task().equals(task)).toList();
            if (!mine.isEmpty() && !base.isEmpty()) differences.put(task, average(mine, value) - average(base, value));
        }
        return differences;
    }

    private static String cell(Map<String, Double> differences, String number) {
        Stats.Interval range = Stats.difference(differences);
        return format(number + " (" + number + " to " + number + ")", mean(differences), range.low(), range.high());
    }

    private static double mean(Map<String, Double> values) {
        return values.values().stream().mapToDouble(Double::doubleValue).average().orElse(0);
    }

    private static List<RunResult> of(List<RunResult> results, String variant) {
        return results.stream().filter(result -> result.variant().equals(variant)).toList();
    }

    private static double average(List<RunResult> runs, ToDoubleFunction<RunResult> value) {
        return runs.stream().mapToDouble(value).average().orElse(0);
    }

    private static String format(String pattern, Object... values) {
        return String.format(Locale.US, pattern, values);
    }
}
