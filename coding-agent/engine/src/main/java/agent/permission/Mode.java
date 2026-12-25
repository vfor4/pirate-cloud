package agent.permission;

import java.util.Arrays;

/** How much the agent may do without asking. */
public enum Mode {
    /** Ask before every edit and command. */
    DEFAULT("default"),
    /** Edits are fine, commands still ask. */
    ACCEPT_EDITS("acceptEdits"),
    /** Only look, change nothing. */
    PLAN("plan"),
    /**
     * Nobody is there. Edits and commands run without a question, because the agent works in a copy of the project and
     * its commands in a container. See {@link agent.Unattended}. You cannot choose this mode.
     */
    UNATTENDED("unattended");

    private final String label;

    Mode(String label) {
        this.label = label;
    }

    public static Mode parse(String text) {
        return Arrays.stream(values())
                .filter(mode -> mode != UNATTENDED && mode.label.equalsIgnoreCase(text))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown mode '" + text + "'. Use default, acceptEdits or plan."));
    }

    @Override
    public String toString() {
        return label;
    }
}
