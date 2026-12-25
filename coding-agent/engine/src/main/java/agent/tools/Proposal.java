package agent.tools;

/**
 * What a call would do, before it does it.
 *
 * @param subject what permission rules are compared with: a real path or an exact command
 * @param title one short line for people
 */
public record Proposal(String subject, String title, Preview preview) {

    /** For a tool that only reads. */
    public static Proposal reading(String path, String title) {
        return new Proposal(path, title, new Preview.Other(title));
    }
}
