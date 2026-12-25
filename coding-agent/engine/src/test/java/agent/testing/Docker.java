package agent.testing;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import agent.tools.Container;
import agent.tools.Processes;
import java.nio.file.Path;

/** Tests with real containers. They are skipped if Docker is not running or the image was never downloaded. */
public final class Docker {

    public static final Container.Settings SETTINGS = new Container.Settings("maven:3-eclipse-temurin-21", 2, 512);

    private static String problem;

    private Docker() {}

    public static Path program() {
        return Processes.find("docker").orElse(null);
    }

    public static synchronized void assumeRunning() throws InterruptedException {
        if (problem == null) {
            String found = Container.problem(program(), SETTINGS.image());
            problem = found == null ? "" : found;
        }
        assumeTrue(problem.isEmpty(), problem);
    }
}
