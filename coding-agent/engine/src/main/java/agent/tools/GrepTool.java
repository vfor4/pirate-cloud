package agent.tools;

import agent.loop.CancelToken;
import agent.permission.SecretFiles;
import agent.permission.Workspace;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public final class GrepTool implements Tool {

    static final int MAX_MATCHES = 100;
    private static final int MAX_LINE_CHARS = 300;
    private static final long MAX_FILE_BYTES = 5_000_000;
    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    private static final ToolSpec SPEC = ToolSpec.of("Grep", """
            Searches inside files with a regular expression. Returns matching lines as path:line: text.

            Use it to find where something is defined, used or configured. Use Glob if you look for a file name, and \
            Read to see the code around a match.

            The pattern is matched against single lines. Escape special characters if you mean them literally, for \
            example deposit\\( for a method call. Search for a short, distinctive word first and make it narrower \
            if there are too many matches.

            Files ignored by git, binary files and files with secrets are left out. At most %d matches are returned."""
            .formatted(MAX_MATCHES), """
            {"type": "object", "required": ["pattern"], "additionalProperties": false, "properties": {
              "pattern": {"type": "string", "description": "Regular expression"},
              "path": {"type": "string", "description": "File or folder to search in. Default: the whole workspace"},
              "glob": {"type": "string", "description": "Only search files that match this pattern (same rules as in Glob), for example *.java"},
              "ignoreCase": {"type": "boolean", "description": "Treat upper and lower case as equal. Default: false"}}}""");

    private record Match(Path file, String line, String text) {}

    private final Workspace workspace;
    private final ProjectFiles files;

    public GrepTool(Workspace workspace, ProjectFiles files) {
        this.workspace = workspace;
        this.files = files;
    }

    @Override
    public ToolSpec spec() {
        return SPEC;
    }

    @Override
    public Access access() {
        return Access.READ;
    }

    @Override
    public Proposal propose(JsonNode input) throws IOException {
        String target = workspace.display(workspace.resolveReadable(input.path("path").asText(".")));
        return Proposal.reading(target, input.get("pattern").asText() + " in " + target);
    }

    @Override
    public ToolOutcome run(JsonNode input, CancelToken cancel) throws Exception {
        String regex = input.get("pattern").asText();
        boolean ignoreCase = input.path("ignoreCase").asBoolean(false);
        Path target = workspace.resolveReadable(input.path("path").asText("."));
        if (!Files.exists(target)) return ToolOutcome.error("There is no " + workspace.display(target) + ".");
        String globText = input.path("glob").asText("");
        GlobPattern glob = globText.isEmpty() ? null : new GlobPattern(globText);

        List<Match> matches;
        try {
            matches = files.ripgrep().isPresent()
                    ? searchWithRipgrep(files.ripgrep().get(), regex, ignoreCase, target, fileFilter(target, glob))
                    : searchWithJava(regex, ignoreCase, target, fileFilter(target, glob));
        } catch (PatternSyntaxException e) {
            return ToolOutcome.error("The pattern is not a valid regular expression: " + e.getDescription()
                    + ". Escape special characters such as ( [ { . * with a backslash.");
        }
        if (matches.isEmpty()) {
            return ToolOutcome.ok("No matches. Check the spelling, try ignoreCase, or search for a shorter part.");
        }
        var text = new StringBuilder();
        for (Match match : matches.subList(0, Math.min(matches.size(), MAX_MATCHES))) {
            text.append("%s:%s: %s\n".formatted(workspace.display(match.file()), match.line(),
                    TextFiles.shorten(match.text().strip(), MAX_LINE_CHARS)));
        }
        if (matches.size() > MAX_MATCHES) {
            text.append("[Only the first " + MAX_MATCHES + " matches are shown. Use a narrower pattern, a glob or a "
                    + "path.]");
        }
        return ToolOutcome.ok(text.toString().stripTrailing());
    }

    /** Both searches filter files the same way, so the result does not depend on whether ripgrep is installed. */
    private Predicate<Path> fileFilter(Path target, GlobPattern glob) {
        if (!Files.isDirectory(target)) return file -> glob == null || glob.matches(file.getFileName().toString());
        Map<Path, Boolean> readableFolders = new HashMap<>();
        return file -> (glob == null || glob.matches(target.relativize(file).toString().replace('\\', '/')))
                && !SecretFiles.isSecret(workspace.root().relativize(file))
                && readableFolders.computeIfAbsent(file.getParent(), workspace::isReadableFolder);
    }

    private List<Match> searchWithRipgrep(
            Path rg, String regex, boolean ignoreCase, Path target, Predicate<Path> isWanted)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of(rg.toString(), "--no-config", "--line-number", "--no-heading",
                "--with-filename", "--null", "--color=never", "--hidden", "--no-require-git", "--sort=path",
                "--max-filesize=5M", "--max-columns=2000", "--max-columns-preview", "--glob=!.git"));
        if (ignoreCase) command.add("--ignore-case");
        command.addAll(List.of("--file=-", "--", target.toString()));
        var result = Processes.run(command, regex + "\n", workspace.root(), TIMEOUT, 20_000_000);
        if (result.exitCode() == 2 && result.out().isEmpty()) {
            throw new PatternSyntaxException(result.err().strip(), regex, -1);
        }

        List<Match> matches = new ArrayList<>();
        Map<Path, Boolean> wanted = new HashMap<>();
        for (String line : result.out().split("\r?\n")) {
            int nameEnd = line.indexOf('\0'); // with --null, a file name can never be confused with the text
            int numberEnd = line.indexOf(':', nameEnd + 1);
            if (nameEnd < 0 || numberEnd < 0) continue;
            Path file = Path.of(line.substring(0, nameEnd));
            if (!wanted.computeIfAbsent(file, isWanted::test)) continue;
            matches.add(new Match(file, line.substring(nameEnd + 1, numberEnd), line.substring(numberEnd + 1)));
            if (matches.size() > MAX_MATCHES) break; // one more than we show, to know that there are more
        }
        if (!result.complete() && matches.size() <= MAX_MATCHES) throw tooSlow();
        return matches;
    }

    private List<Match> searchWithJava(String regex, boolean ignoreCase, Path target, Predicate<Path> isWanted)
            throws IOException, InterruptedException {
        Pattern pattern = Pattern.compile(regex, ignoreCase ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0);
        List<Path> candidates = Files.isDirectory(target) ? files.list(target) : List.of(target);
        List<Match> matches = new ArrayList<>();
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        for (Path file : candidates) {
            if (System.nanoTime() > deadline) throw tooSlow();
            if (!isWanted.test(file) || Files.size(file) > MAX_FILE_BYTES) continue;
            try (BufferedReader reader = TextFiles.openIfText(file, null)) {
                if (reader == null) continue;
                int number = 0;
                for (String line; (line = reader.readLine()) != null; ) {
                    number++;
                    if (!pattern.matcher(new GuardedText(line, deadline)).find()) continue;
                    matches.add(new Match(file, String.valueOf(number), line));
                    if (matches.size() > MAX_MATCHES) return matches;
                }
            }
        }
        return matches;
    }

    /** Never report "no matches" for a search that did not finish. The model would believe it. */
    private static IllegalStateException tooSlow() {
        return new IllegalStateException(
                "The search was stopped because it took too long. Use a simpler pattern, a path or a glob.");
    }

    /**
     * Some patterns, such as (a+)+b, make Java search almost forever, and Java offers no way to stop it. But it has
     * to ask for each character, so this is the place to notice a cancel or the time limit.
     */
    private static final class GuardedText implements CharSequence {
        private final String text;
        private final long deadline;
        private int reads;

        GuardedText(String text, long deadline) {
            this.text = text;
            this.deadline = deadline;
        }

        @Override
        public char charAt(int index) {
            if ((++reads & 0xFFF) == 0 && (Thread.currentThread().isInterrupted() || System.nanoTime() > deadline)) {
                throw tooSlow();
            }
            return text.charAt(index);
        }

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return text.subSequence(start, end);
        }

        @Override
        public String toString() {
            return text;
        }
    }
}
