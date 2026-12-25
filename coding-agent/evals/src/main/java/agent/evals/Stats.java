package agent.evals;

import java.util.Arrays;
import java.util.Map;
import java.util.Random;

/** With few runs, much of what you see is luck. These numbers say how much. */
final class Stats {

    record Interval(double low, double high) {
        boolean excludesZero() {
            return low > 0 || high < 0;
        }
    }

    private static final double Z = 1.96; // for 95%
    private static final int SAMPLES = 10_000;

    private Stats() {}

    /** Where the true pass rate probably is (Wilson interval). Also right for few runs and for 0% or 100%. */
    static Interval passRate(int passed, int runs) {
        if (runs == 0) return new Interval(0, 1);
        double rate = (double) passed / runs;
        double square = Z * Z / runs;
        double middle = (rate + square / 2) / (1 + square);
        double spread = Z / (1 + square) * Math.sqrt(rate * (1 - rate) / runs + square / (4 * runs));
        return new Interval(Math.max(0, middle - spread), Math.min(1, middle + spread));
    }

    /**
     * Where the average difference between two variants probably is. It compares per task, because some tasks are
     * harder than others. Then it asks: how would the result look with a different choice of tasks (bootstrap)?
     *
     * @param differences for each task: the variant's average minus the baseline's average
     */
    static Interval difference(Map<String, Double> differences) {
        double[] values = differences.values().stream().mapToDouble(Double::doubleValue).toArray();
        if (values.length == 0) return new Interval(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);
        var random = new Random(1); // always the same, so that the same results give the same report
        double[] means = new double[SAMPLES];
        for (int i = 0; i < SAMPLES; i++) {
            double sum = 0;
            for (int j = 0; j < values.length; j++) sum += values[random.nextInt(values.length)];
            means[i] = sum / values.length;
        }
        Arrays.sort(means);
        return new Interval(means[(int) (SAMPLES * 0.025)], means[(int) (SAMPLES * 0.975)]);
    }
}
