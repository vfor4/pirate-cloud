package agent;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import agent.config.Config;
import agent.loop.CancelToken;
import agent.loop.TurnEnd;
import agent.message.History;
import agent.permission.Workspace;
import agent.ui.TerminalUi;
import java.nio.file.Files;
import java.nio.file.Path;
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
        var loop = Main.connect(Config.load(null), new Workspace(project), temp.resolve("trace.jsonl"),
                new TerminalUi(System.out, System.out, true));
        var history = new History();

        var first = loop.runTurn(history, "Where is the deposit amount validated?", new CancelToken());
        assertEquals(TurnEnd.COMPLETED, first.end(), first.text());
        assertTrue(first.text().contains("Limits.java"), first.text());

        var second = loop.runTurn(history, "What is the highest amount allowed?", new CancelToken());
        assertEquals(TurnEnd.COMPLETED, second.end(), second.text());
        assertTrue(second.text().replaceAll("[,.]", "").contains("5000"), second.text());
    }
}
