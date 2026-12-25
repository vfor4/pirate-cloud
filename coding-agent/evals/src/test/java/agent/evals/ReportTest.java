package agent.evals;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReportTest {

    @Test
    void theRangeOfAPassRateIsWideForFewRuns() {
        Stats.Interval few = Stats.passRate(9, 10);
        assertEquals(0.596, few.low(), 0.001); // known values of the Wilson interval
        assertEquals(0.982, few.high(), 0.001);
        assertEquals(1, Stats.passRate(30, 30).high(), 1e-9);
        assertTrue(Stats.passRate(30, 30).low() < 0.9, "30 of 30 does not prove 100%");
    }

    @Test
    void aDifferenceCountsOnlyIfItShowsInMostTasks() {
        assertFalse(Stats.difference(Map.of("a", -100.0, "b", 0.0, "c", 0.0, "d", 0.0)).excludesZero());
        assertTrue(Stats.difference(Map.of("a", -60.0, "b", -30.0, "c", -40.0, "d", -50.0)).excludesZero());
    }

    @Test
    void theReportSaysWhatIsClearAndWhatIsNot() {
        List<RunResult> results = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            for (int run = 1; run <= 2; run++) {
                results.add(result("baseline", "t" + i, run, true, 0.10));
                results.add(result("bad", "t" + i, run, i < 3, 0.10));
                results.add(result("same", "t" + i, run, true, i % 2 == 0 ? 0.11 : 0.09));
                results.add(result("cheap", "t" + i, run, true, 0.01));
            }
        }
        String report = Report.of(results);
        assertTrue(report.contains("| baseline | 20 of 20 | 84% and 100% |"), report);
        assertTrue(line(report, "| bad | -70").endsWith("| clearly solves less |"), report);
        assertTrue(line(report, "| same | +0").endsWith("| no clear difference |"), report);
        assertTrue(line(report, "| cheap | +0").endsWith("| clearly cheaper |"), report);
        assertTrue(report.contains("| t0 | 2 of 2 | 2 of 2 | 2 of 2 | 2 of 2 |"), report);
    }

    private static String line(String report, String start) {
        return report.lines().filter(line -> line.startsWith(start)).findFirst().orElse("no line " + start);
    }

    private static RunResult result(String variant, String task, int run, boolean passed, double cost) {
        return new RunResult(variant, task, run, passed, "completed", 5, 10, cost, 0.8, 0, "");
    }
}
