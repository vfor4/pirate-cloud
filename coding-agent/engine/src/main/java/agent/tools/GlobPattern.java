package agent.tools;

import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * File patterns that behave the same on every system. Java's own matcher does not find {@code src/A.java} with
 * {@code src/**}{@code /A.java}, which surprises both people and models.
 */
public final class GlobPattern {

    private final Pattern regex;
    private final boolean nameOnly;

    public GlobPattern(String glob) {
        this(glob, false);
    }

    public GlobPattern(String glob, boolean ignoreCase) {
        String clean = glob.replace('\\', '/').replaceFirst("^(\\./|/)+", "");
        this.nameOnly = !glob.replace('\\', '/').contains("/");
        try {
            this.regex = Pattern.compile(toRegex(clean), ignoreCase ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("'" + glob + "' is not a valid file pattern. Example: src/**/*.java");
        }
    }

    /** @param path relative, with forward slashes. A pattern without a slash matches the file name in any folder. */
    public boolean matches(String path) {
        return regex.matcher(nameOnly ? path.substring(path.lastIndexOf('/') + 1) : path).matches();
    }

    private static String toRegex(String glob) {
        var regex = new StringBuilder();
        int braces = 0;
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            switch (c) {
                case '*' -> {
                    if (!glob.startsWith("**", i)) {
                        regex.append("[^/]*");
                    } else if (glob.startsWith("**/", i)) {
                        regex.append("(?:.*/)?"); // "**/" also matches no folder at all
                        i += 2;
                    } else {
                        regex.append(".*");
                        i++;
                    }
                }
                case '?' -> regex.append("[^/]");
                case '{' -> {
                    regex.append("(?:");
                    braces++;
                }
                case '}' -> {
                    regex.append(braces > 0 ? ")" : "\\}");
                    if (braces > 0) braces--;
                }
                case ',' -> regex.append(braces > 0 ? "|" : ",");
                default -> regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return regex.toString();
    }
}
