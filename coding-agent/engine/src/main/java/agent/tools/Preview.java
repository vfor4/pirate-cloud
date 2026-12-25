package agent.tools;

/** What the user sees before saying yes. */
public sealed interface Preview {

    /** @param before null if the file is new */
    record Edit(String path, String before, String after) implements Preview {}

    record Command(String command, String folder) implements Preview {}

    record Other(String text) implements Preview {}
}
