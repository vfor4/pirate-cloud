package agent.loop;

import static agent.testing.FakeLlmClient.call;
import static org.junit.jupiter.api.Assertions.*;

import agent.llm.Usage;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class LoopGuardTest {

    private static final Usage ONE_CENT = new Usage(0, 0, 0, 0, 0.01);

    @Test
    void stopsWhenTheStepsAreUsedUp() {
        var guard = new LoopGuard(new LoopLimits(2, 1.00, 3));
        guard.recordStep(ONE_CENT);
        assertEquals(Optional.empty(), guard.limitReached());
        guard.recordStep(ONE_CENT);
        assertEquals(Optional.of(TurnEnd.MAX_STEPS), guard.limitReached());
    }

    @Test
    void stopsWhenTheMoneyIsUsedUp() {
        var guard = new LoopGuard(new LoopLimits(50, 0.01, 3));
        guard.recordStep(ONE_CENT);
        assertEquals(Optional.of(TurnEnd.MAX_COST), guard.limitReached());
    }

    @Test
    void noticesTheSameCallThreeTimesInARow() {
        var guard = new LoopGuard(LoopLimits.DEFAULT);
        assertFalse(guard.isRepeating(List.of(call("c1", "Read", Map.of("value", "a")))));
        assertFalse(guard.isRepeating(List.of(call("c2", "Read", Map.of("value", "a")))));
        assertTrue(guard.isRepeating(List.of(call("c3", "Read", Map.of("value", "a")))));
    }

    @Test
    void allowsTheSameCallAgainAfterOtherWork() {
        var guard = new LoopGuard(LoopLimits.DEFAULT);
        for (int i = 0; i < 5; i++) {
            assertFalse(guard.isRepeating(List.of(call("t" + i, "Bash", Map.of("value", "mvn test")))));
            assertFalse(guard.isRepeating(List.of(call("e" + i, "Edit", Map.of("value", "fix " + i)))));
        }
    }
}
