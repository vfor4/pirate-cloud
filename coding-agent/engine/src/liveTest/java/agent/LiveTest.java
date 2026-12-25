package agent;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import agent.config.Config;
import agent.loop.CancelToken;
import agent.loop.TurnEnd;
import agent.permission.Approver;
import agent.permission.Mode;
import agent.permission.PermissionGate;
import agent.permission.RulePermissionEngine;
import agent.permission.RuleStore;
import agent.permission.Workspace;
import agent.session.AgentSession;
import agent.ui.TerminalUi;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Calls the real model. Costs a few cents. Shows what no fake can: that the API accepts our history. */
class LiveTest {

    @TempDir Path temp;

    @Test
    void answersAQuestionAboutCodeAndThenAFollowUp() throws Exception {
        assumeTrue(System.getenv("ANTHROPIC_API_KEY") != null, "ANTHROPIC_API_KEY is not set");
        Path project = Files.createDirectories(temp.resolve("project"));
        Files.writeString(project.resolve("Account.java"), """
                class Account {
                    void deposit(int amount) {
                        Limits.check(amount);
                    }
                }
                """);
        Files.writeString(project.resolve("Limits.java"), """
                class Limits {
                    static void check(int amount) {
                        if (amount <= 0 || amount > 5000) throw new IllegalArgumentException();
                    }
                }
                """);
        AgentSession session = session(project, Approver.NOBODY);

        var first = session.runTurn("Where is the deposit amount validated?", new CancelToken());
        assertEquals(TurnEnd.COMPLETED, first.end(), first.text());
        assertTrue(first.text().contains("Limits.java"), first.text());

        var second = session.runTurn("What is the highest amount allowed?", new CancelToken());
        assertEquals(TurnEnd.COMPLETED, second.end(), second.text());
        assertTrue(second.text().replaceAll("[,.]", "").contains("5000"), second.text());
    }

    @Test
    void fixesAFailingTest() throws Exception {
        assumeTrue(System.getenv("ANTHROPIC_API_KEY") != null, "ANTHROPIC_API_KEY is not set");
        Path project = Files.createDirectories(temp.resolve("price"));
        try (var files = Files.list(Path.of("../samples/price"))) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Files.copy(file, project.resolve(file.getFileName()));
            }
        }
        // Says yes to edits and to the test command, and to nothing else.
        AgentSession session = session(project, request -> {
            boolean ok = !request.tool().equals("Bash") || request.title().contains("test.sh");
            System.out.println((ok ? "[allowed] " : "[denied] ") + request.title());
            return ok ? new Approver.AllowOnce() : new Approver.Deny("Only bash test.sh is allowed");
        });
        var result = session.runTurn("The test in this project fails (bash test.sh). Fix the bug.", new CancelToken());
        assertEquals(TurnEnd.COMPLETED, result.end(), result.text());
        assertTrue(Files.readString(project.resolve("Price.java")).contains(">= BULK_QUANTITY"));
    }

    private AgentSession session(Path project, Approver approver) throws Exception {
        var workspace = new Workspace(project);
        var rules = new RuleStore(temp.resolve("permissions.json"), List.of());
        var permissions = new PermissionGate(new RulePermissionEngine(), rules, approver, Mode.DEFAULT);
        return Main.connect(Config.load(null), workspace, temp.resolve("home"), "live", permissions,
                new TerminalUi(System.out, System.out, true));
    }
}
