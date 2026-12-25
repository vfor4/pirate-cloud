package agent.skills;

import static agent.testing.FakeLlmClient.call;
import static org.junit.jupiter.api.Assertions.*;

import agent.testing.TestAgent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SkillsTest {

    private static final Path SAMPLE = Path.of("../samples/price/.agent/skills/add-discount/SKILL.md");

    @TempDir Path temp;

    private void skill(String folder, String text) throws IOException {
        Path target = Files.createDirectories(temp.resolve(folder));
        Files.writeString(target.resolve("SKILL.md"), text);
    }

    @Test
    void theModelSeesOnlyTheDescriptionUntilItLoadsTheSkill() throws Exception {
        skill("project/.agent/skills/add-discount", Files.readString(SAMPLE));
        var agent = new TestAgent(temp, TestAgent.ALLOW_ALL);

        var result = agent.turn(call("c1", "Skill", Map.of("name", "add-discount"))).getFirst();

        assertTrue(agent.request(0).contains("add-discount: Add or change a discount"), "the description is there");
        assertFalse(agent.request(0).contains("whole cents"), "the instructions are not");
        assertTrue(result.text().contains("whole cents"));
        assertFalse(agent.llm.requests().getFirst().system().contains("Add or change a discount"),
                "text from a project must not get into the system prompt");
    }

    @Test
    void theUsersSkillWinsOverTheProjects() throws Exception {
        skill("project/.agent/skills/review", "---\nname: review\ndescription: from the project\n---\nproject text");
        skill("home/skills/review", "---\r\nname: review\r\ndescription: from the user\r\n---\r\nuser text");
        var agent = new TestAgent(temp, TestAgent.ALLOW_ALL);
        var result = agent.turn(call("c1", "Skill", Map.of("name", "review"))).getFirst();
        assertTrue(result.text().endsWith("user text"), result.text());
        assertFalse(agent.request(0).contains("from the project"));
    }

    @Test
    void aWrongNameIsAnsweredWithTheRightOnes() throws Exception {
        skill("home/skills/review", "---\ndescription: d\n---\ntext");
        var agent = new TestAgent(temp, TestAgent.ALLOW_ALL);
        var result = agent.turn(call("c1", "Skill", Map.of("name", "../../etc"))).getFirst();
        assertTrue(result.isError() && result.text().contains("[review]"), result.text());
    }

    @Test
    void withoutSkillsThereIsNoToolForThem() throws Exception {
        skill("home/skills/broken", "no head at all");
        var agent = new TestAgent(temp, TestAgent.ALLOW_ALL);
        agent.turn();
        var request = agent.llm.requests().getFirst();
        assertTrue(request.tools().stream().noneMatch(tool -> tool.name().equals("Skill")));
        assertFalse(request.system().contains("Skill"));
    }
}
