package agent.config;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigTest {

    @TempDir Path dir;

    @Test
    void anOverrideChangesOnlyWhatItNames() throws Exception {
        Path file = Files.writeString(dir.resolve("c.json"), "{\"effort\":\"high\",\"limits\":{\"maxSteps\":5}}");
        Config config = Config.load(file);
        assertEquals("high", config.effort());
        assertEquals(5, config.limits().maxSteps());
        assertEquals(2.00, config.limits().maxCostUsd());
        assertEquals("claude-sonnet-5-6", config.models().main());
    }

    @Test
    void aMisspelledSettingIsAnError() throws Exception {
        Path file = Files.writeString(dir.resolve("c.json"), "{\"limits\":{\"maxStep\":5}}");
        assertThrows(Exception.class, () -> Config.load(file));
    }
}
