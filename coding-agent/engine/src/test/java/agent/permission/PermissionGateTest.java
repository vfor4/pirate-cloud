package agent.permission;

import static org.junit.jupiter.api.Assertions.*;

import agent.permission.Rule.Effect;
import agent.tools.Access;
import agent.tools.Preview;
import agent.tools.Proposal;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What happens after the engine said "ask". The engine itself is a stand-in here. */
class PermissionGateTest {

    @TempDir Path temp;
    private Path file;
    private RuleStore rules;
    private final AtomicReference<ApprovalRequest> asked = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        file = temp.resolve("p/permissions.json");
        rules = new RuleStore(file, List.of());
    }

    private PermissionGate.Verdict check(boolean fromRule, Approver.Answer answer, Access access, String subject)
            throws InterruptedException {
        var gate = new PermissionGate((query, mode, all) -> new Decision.Ask("why", fromRule), rules, request -> {
            asked.set(request);
            return answer;
        }, Mode.DEFAULT);
        String tool = access == Access.EDIT ? "Write" : "Bash";
        return gate.check("c1", tool, access, new Proposal(subject, subject, new Preview.Other(subject)));
    }

    @Test
    void nobodyCanSwitchToUnattendedOrBack() {
        assertThrows(IllegalArgumentException.class, () -> Mode.parse("unattended"));
        for (Mode[] change : new Mode[][] {{Mode.DEFAULT, Mode.UNATTENDED}, {Mode.UNATTENDED, Mode.ACCEPT_EDITS}}) {
            var gate = new PermissionGate(new RulePermissionEngine(), rules, Approver.NOBODY, change[0]);
            assertThrows(RuntimeException.class, () -> gate.setMode(change[1]));
            assertEquals(change[0], gate.mode());
        }
    }

    @Test
    void alwaysStoresExactlyThisCommandForLaterSessions() throws Exception {
        assertTrue(check(false, new Approver.AllowAlways(), Access.EXECUTE, "gradlew test").allowed());
        List<Rule> later = new RuleStore(file, List.of()).rules();
        assertEquals(new Rule(Effect.ALLOW, "Bash", "gradlew test"), later.getLast());
    }

    @Test
    void onceStoresNothing() throws Exception {
        assertTrue(check(false, new Approver.AllowOnce(), Access.EXECUTE, "gradlew test").allowed());
        assertFalse(Files.exists(file));
    }

    @Test
    void alwaysForAFileInTheRootDoesNotCoverOtherFolders() throws Exception {
        check(false, new Approver.AllowAlways(), Access.EDIT, "A.java");
        Rule rule = rules.rules().getLast();
        assertTrue(rule.matches(new PermissionQuery("Edit", Access.EDIT, "A.java")));
        assertFalse(rule.matches(new PermissionQuery("Edit", Access.EDIT, "sub/A.java")));
    }

    @Test
    void alwaysIsNotOfferedWhereItWouldBeUselessOrTooWide() throws Exception {
        check(true, new Approver.AllowOnce(), Access.EXECUTE, "x");
        assertNull(asked.get().alwaysRule(), "an ask rule is stronger than the allow rule we would store");
        check(false, new Approver.AllowOnce(), Access.EDIT, "src/*.java");
        assertNull(asked.get().alwaysRule(), "the name of this file would become a pattern for others");
    }

    @Test
    void aBrokenRuleFileIsAnErrorAndNotAnEmptyList() throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"deny\": [\"Bash(rm*\"]}");
        assertThrows(IOException.class, () -> new RuleStore(file, List.of()));
    }
}
