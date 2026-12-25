package agent.permission;

import static org.junit.jupiter.api.Assertions.*;

import agent.permission.Rule.Effect;
import agent.tools.Access;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class RuleTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            ALLOW | Bash(git status)  | git status             | true
            ALLOW | Bash(git status)  | git status; rm -rf .   | false
            ALLOW | Bash(git *)       | git status             | false
            ALLOW | Bash(ls *.java)   | ls *.java              | true
            ALLOW | Bash              | anything               | true
            DENY  | Bash(git push*)   | git push --force       | true
            DENY  | Bash(git push*)   | GIT PUSH               | true
            DENY  | Bash(*rm -rf*)    | cd x && rm -rf .       | true
            DENY  | Bash(a.c)         | abc                    | false
            DENY  | Bash(echo (hi))   | echo (hi)              | true
            """)
    void matchesCommands(Effect effect, String rule, String command, boolean expected) {
        var query = new PermissionQuery("Bash", Access.EXECUTE, command);
        assertEquals(expected, Rule.parse(effect, rule).matches(query));
    }

    @Test
    void anEditRuleAlsoCoversWriteAndIsStricterForAllow() {
        var write = new PermissionQuery("Write", Access.EDIT, "Docs/a.md");
        assertTrue(Rule.parse(Effect.DENY, "Edit(docs/**)").matches(write), "deny ignores upper and lower case");
        assertFalse(Rule.parse(Effect.ALLOW, "Edit(docs/**)").matches(write));
        assertTrue(Rule.parse(Effect.ALLOW, "Edit(Docs/**)").matches(write));
        assertFalse(Rule.parse(Effect.DENY, "Edit").matches(new PermissionQuery("Bash", Access.EXECUTE, "x")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "(x)", "Bash(ls", "Write(src/**)", "Read(secret/**)", "Grep"})
    void refusesRulesThatWouldNotDoWhatTheyPromise(String text) {
        assertThrows(IllegalArgumentException.class, () -> Rule.parse(Effect.DENY, text));
    }
}
