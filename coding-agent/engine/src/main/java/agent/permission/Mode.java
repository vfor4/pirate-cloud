package agent.permission;

import java.util.Arrays;

/** How much the agent may do without asking. */
public enum Mode {
    /** Ask before every edit and command. */
    DEFAULT("default"),
    /** Edits are fine, commands still ask. */
    ACCEPT_EDITS("acceptEdits"),
    /** Only look, change nothing. */
    PLAN("plan");

    private final String label;

    Mode(String label) {
        this.label = label;
    }

    public static Mode parse(String text) {
        return Arrays.stream(values())
                .filter(mode -> mode.label.equalsIgnoreCase(text))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown mode '" + text + "'. Use default, acceptEdits or plan."));
    }

    @Override
    public String toString() {
        return label;
    }
}
