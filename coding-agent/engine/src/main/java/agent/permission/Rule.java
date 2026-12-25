package agent.permission;

import agent.tools.Access;
import agent.tools.GlobPattern;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * One permission rule, such as {@code deny Edit(docs/**)} or {@code allow Bash(gradlew test)}.
 *
 * <p>Deny and ask rules match generously, allow rules match strictly. If a rule is misunderstood, the result should
 * be one question too many and never one command too many.
 *
 * <p><b>Command rules are not a sandbox.</b> They compare text, and there are many ways to write the same command.
 * A deny rule stops accidents, not somebody who tries.
 *
 * @param tool "Edit" covers every tool that changes files
 * @param pattern a file pattern for Edit, a command for Bash, or null for every call of the tool
 */
public record Rule(Effect effect, String tool, String pattern) {

    public enum Effect { ALLOW, ASK, DENY }

    private static final Set<String> READING_TOOLS = Set.of("Read", "Glob", "Grep");

    /**
     * Always active. The allowlist is this short because a command is quickly less harmless than it looks: even
     * "git status" can start programs that are named in the project's own .git/config.
     *
     * <p>The ask rules cover files that some program will execute later. Editing them is like running a command, so
     * acceptEdits must not be enough.
     */
    public static final List<Rule> BUILT_IN = Stream.concat(
            Stream.of("Bash(pwd)", "Bash(ls)", "Bash(ls -la)").map(text -> parse(Effect.ALLOW, text)),
            Stream.of("**/.git", "**/.git/**", "**/.vscode/**", "**/.idea/**", "**/.husky/**", "**/.github/**",
                            "**/.mvn/**", "**/gradle/wrapper/**", "gradlew", "gradlew.bat", "mvnw", "mvnw.cmd")
                    .map(pattern -> new Rule(Effect.ASK, "Edit", pattern)))
            .toList();

    /** Reads the text form without the effect: {@code Bash}, {@code Bash(command)} or {@code Edit(pattern)}. */
    public static Rule parse(Effect effect, String text) {
        int open = text.indexOf('(');
        String tool = (open < 0 ? text : text.substring(0, open)).strip();
        if (tool.isEmpty() || (open >= 0 && !text.endsWith(")"))) {
            throw new IllegalArgumentException("Bad rule '" + text + "'. Examples: Edit(src/**), Bash(gradlew test)");
        }
        if (tool.equals("Write")) {
            throw new IllegalArgumentException("Bad rule '" + text + "'. Use Edit(...), it covers Write as well.");
        }
        if (READING_TOOLS.contains(tool)) {
            // Grep can reach a file without naming it, so such a rule would only look safe.
            throw new IllegalArgumentException("Bad rule '" + text + "'. There are no rules for reading.");
        }
        return new Rule(effect, tool, open < 0 ? null : text.substring(open + 1, text.length() - 1));
    }

    public boolean matches(PermissionQuery query) {
        boolean isEditRule = tool.equals("Edit");
        if (isEditRule ? query.access() != Access.EDIT : !tool.equals(query.tool())) return false;
        if (pattern == null) return true;
        boolean strict = effect == Effect.ALLOW;
        if (isEditRule) return new GlobPattern(pattern, !strict).matches(query.subject());
        // With a wildcard, "allow git status*" would also allow "git status; rm -rf ." So allow means this exact text.
        return strict ? pattern.equals(query.subject()) : wildcard(pattern).matcher(query.subject()).matches();
    }

    private static Pattern wildcard(String pattern) {
        String regex = Stream.of(pattern.split("\\*", -1)).map(Pattern::quote).collect(Collectors.joining(".*"));
        return Pattern.compile(regex, Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    }

    /** The form that {@link #parse} reads. */
    public String text() {
        return pattern == null ? tool : tool + "(" + pattern + ")";
    }

    @Override
    public String toString() {
        return effect.name().toLowerCase(Locale.ROOT) + " " + text();
    }
}
