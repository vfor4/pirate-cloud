package agent.tools;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;

/** The place where the agent's commands run: on this computer ({@link Shell}) or in a {@link Container}. */
public interface CommandRunner {

    /** @param exitCode -1 if it was stopped because of the time limit */
    record Result(String output, int exitCode, boolean timedOut) {}

    /** What the model has to know about this place, as list items for the description of the tool. */
    String describe();

    /** When this returns or throws, nothing that the command started is still running. */
    Result run(String command, Path folder, Duration timeout) throws IOException, InterruptedException;
}
