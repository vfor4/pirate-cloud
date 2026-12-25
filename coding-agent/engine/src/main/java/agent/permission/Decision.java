package agent.permission;

/** The answer of the {@link PermissionEngine}. {@code why} names the rule or the mode, for the user and the trace. */
public sealed interface Decision {
    String why();

    record Allow(String why) implements Decision {}

    /**
     * @param fromRule true if an ask rule matched. Ask rules are stronger than allow rules, so "always allow" would
     *     have no effect and must not be offered.
     */
    record Ask(String why, boolean fromRule) implements Decision {}

    record Deny(String why) implements Decision {}
}
