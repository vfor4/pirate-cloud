package agent.permission;

import static agent.permission.Mode.*;
import static org.junit.jupiter.api.Assertions.*;

import agent.permission.Rule.Effect;
import agent.tools.Access;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The decision table. It says who wins when several rules and the mode disagree. */
class RulePermissionEngineTest {

    private static final PermissionQuery READ = new PermissionQuery("Read", Access.READ, "src/A.java");
    private static final PermissionQuery EDIT = new PermissionQuery("Edit", Access.EDIT, "src/A.java");
    private static final PermissionQuery WRITE = new PermissionQuery("Write", Access.EDIT, "src/A.java");
    private static final PermissionQuery BASH = new PermissionQuery("Bash", Access.EXECUTE, "gradlew test");

    private final PermissionEngine engine = new RulePermissionEngine();

    private static List<Rule> rules(String... rules) {
        List<Rule> list = new ArrayList<>();
        for (String rule : rules) {
            String[] parts = rule.split(" ", 2);
            list.add(Rule.parse(Effect.valueOf(parts[0].toUpperCase()), parts[1]));
        }
        return list;
    }

    private static PermissionQuery command(String command) {
        return new PermissionQuery("Bash", Access.EXECUTE, command);
    }

    // ---- modes ----

    @Test
    void defaultModeReadsFreelyAndAsksForTheRest() {
        assertInstanceOf(Decision.Allow.class, engine.check(READ, DEFAULT, rules()));
        for (var query : List.of(EDIT, WRITE, BASH)) {
            var ask = assertInstanceOf(Decision.Ask.class, engine.check(query, DEFAULT, rules()));
            assertFalse(ask.fromRule());
            assertTrue(ask.why().contains("default"), ask.why());
        }
    }

    @Test
    void acceptEditsStillAsksForCommands() {
        assertInstanceOf(Decision.Allow.class, engine.check(EDIT, ACCEPT_EDITS, rules()));
        assertInstanceOf(Decision.Allow.class, engine.check(WRITE, ACCEPT_EDITS, rules()));
        assertInstanceOf(Decision.Ask.class, engine.check(BASH, ACCEPT_EDITS, rules()));
    }

    @Test
    void planModeOnlyReadsEvenWithAllowRules() {
        assertInstanceOf(Decision.Allow.class, engine.check(READ, PLAN, rules()));
        for (var query : List.of(EDIT, WRITE, BASH)) {
            var deny = assertInstanceOf(
                    Decision.Deny.class, engine.check(query, PLAN, rules("allow Edit", "allow Bash", "ask Edit")));
            assertTrue(deny.why().contains("plan"), deny.why());
        }
    }

    @Test
    void unattendedNeverAsks() {
        for (var query : List.of(READ, EDIT, WRITE, BASH)) {
            assertInstanceOf(Decision.Allow.class, engine.check(query, UNATTENDED, rules()));
        }
        var other = new PermissionQuery("mcp__mail__send", Access.EXECUTE, "{}");
        assertInstanceOf(Decision.Deny.class, engine.check(other, UNATTENDED, rules()));
        assertInstanceOf(Decision.Allow.class, engine.check(other, UNATTENDED, rules("allow mcp__mail__send")));
        for (String rule : List.of("ask Bash", "deny Bash")) {
            var deny = assertInstanceOf(Decision.Deny.class, engine.check(BASH, UNATTENDED, rules(rule, "allow Bash")));
            assertFalse(deny.why().isBlank());
        }
    }

    // ---- who wins ----

    @ParameterizedTest
    @EnumSource(Mode.class)
    void denyAlwaysWinsWhateverTheOrder(Mode mode) {
        var denyLast = engine.check(BASH, mode, rules("allow Bash", "ask Bash", "deny Bash(gradlew*)"));
        var denyFirst = engine.check(BASH, mode, rules("deny Bash(gradlew*)", "ask Bash", "allow Bash"));
        assertEquals(new Decision.Deny("deny Bash(gradlew*)"), denyLast);
        assertEquals(denyLast, denyFirst);
    }

    @Test
    void askBeatsAllowAndAcceptEdits() {
        var expected = new Decision.Ask("ask Edit(src/**)", true);
        assertEquals(expected, engine.check(EDIT, ACCEPT_EDITS, rules("allow Edit(src/**)", "ask Edit(src/**)")));
        assertEquals(expected, engine.check(EDIT, DEFAULT, rules("ask Edit(src/**)", "allow Edit(src/**)")));
    }

    @Test
    void anAllowRuleSavesTheQuestion() {
        assertEquals(new Decision.Allow("allow Bash(gradlew test)"),
                engine.check(BASH, DEFAULT, rules("allow Bash(gradlew test)")));
        assertInstanceOf(Decision.Allow.class, engine.check(EDIT, DEFAULT, rules("allow Edit(src/**)")));
    }

    @Test
    void aRuleThatDoesNotMatchChangesNothing() {
        assertInstanceOf(Decision.Ask.class,
                engine.check(BASH, DEFAULT, rules("allow Bash(gradlew build)", "allow Edit", "deny Bash(rm*)")));
    }

    // ---- with the built-in rules ----

    @Test
    void onlyTheSmallListOfCommandsRunsWithoutAsking() {
        assertInstanceOf(Decision.Allow.class, engine.check(command("ls"), DEFAULT, Rule.BUILT_IN));
        for (String command : List.of("ls; rm -rf .", "ls -la /", "git status", "ls\nrm -rf .", "LS")) {
            assertInstanceOf(Decision.Ask.class, engine.check(command(command), ACCEPT_EDITS, Rule.BUILT_IN), command);
        }
    }

    @Test
    void editingFilesThatGetExecutedAlwaysAsks() {
        for (String path : List.of(".git/hooks/pre-commit", ".vscode/tasks.json", "sub/.VSCODE/tasks.json", "gradlew")) {
            var query = new PermissionQuery("Write", Access.EDIT, path);
            var ask = assertInstanceOf(Decision.Ask.class, engine.check(query, ACCEPT_EDITS, Rule.BUILT_IN), path);
            assertTrue(ask.fromRule());
        }
    }
}
