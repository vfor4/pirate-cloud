package agent.permission;

import agent.permission.Rule.Effect;
import agent.tools.Access;
import java.util.List;
import java.util.Optional;

/**
 * Decides by rules first and by mode second. The first line that applies wins:
 *
 * <ol>
 *   <li>A deny rule matches: Deny. Nothing can overrule it.
 *   <li>Plan mode, and the call is not READ: Deny. An allow rule does not help here.
 *   <li>An ask rule matches: Ask with {@code fromRule = true}, even if an allow rule matches as well. In unattended
 *       mode nobody could answer, so there it is Deny.
 *   <li>An allow rule matches: Allow.
 *   <li>The call is READ: Allow. The workspace and secret-file checks have already happened.
 *   <li>The call is EDIT and the mode is acceptEdits: Allow.
 *   <li>The mode is unattended: Allow edits and Bash, whose commands run in a container. Deny the rest, such as MCP
 *       tools.
 *   <li>Everything else: Ask with {@code fromRule = false}. What nobody thought of must never run silently.
 * </ol>
 *
 * <p>{@code why} is the matching rule as text ({@link Rule#toString}), or it names the mode, for example "plan mode".
 */
public final class RulePermissionEngine implements PermissionEngine {

    @Override
    public Decision check(PermissionQuery query, Mode mode, List<Rule> rules) {
        boolean onlyReads = query.access() == Access.READ;

        Optional<Rule> deny = firstMatch(Effect.DENY, query, rules);
        if (deny.isPresent()) return new Decision.Deny(deny.get().toString());

        if (mode == Mode.PLAN && !onlyReads) return new Decision.Deny("plan mode: only reading is allowed");

        Optional<Rule> ask = firstMatch(Effect.ASK, query, rules);
        if (ask.isPresent() && mode == Mode.UNATTENDED) return new Decision.Deny(ask.get().toString());
        if (ask.isPresent()) return new Decision.Ask(ask.get().toString(), true);

        Optional<Rule> allow = firstMatch(Effect.ALLOW, query, rules);
        if (allow.isPresent()) return new Decision.Allow(allow.get().toString());

        if (onlyReads) return new Decision.Allow("reading inside the workspace");
        if (query.access() == Access.EDIT && mode == Mode.ACCEPT_EDITS) {
            return new Decision.Allow("acceptEdits mode");
        }
        if (mode == Mode.UNATTENDED) {
            return query.access() == Access.EDIT || query.tool().equals("Bash")
                    ? new Decision.Allow("unattended mode: it only reaches the working copy")
                    : new Decision.Deny("unattended mode: this tool is not on the list of the task");
        }
        String what = query.access() == Access.EDIT ? "edits" : "commands";
        return new Decision.Ask(mode + " mode: ask before " + what, false);
    }

    /** One effect at a time. That is what makes the order of the rules in the list unimportant. */
    private static Optional<Rule> firstMatch(Effect effect, PermissionQuery query, List<Rule> rules) {
        return rules.stream().filter(rule -> rule.effect() == effect && rule.matches(query)).findFirst();
    }
}
