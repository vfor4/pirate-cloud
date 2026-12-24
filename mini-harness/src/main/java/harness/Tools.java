package harness;

import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.Tool;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

/** What the agent can do, plus the safety rules around it. */
class Tools {
    static final int MAX_OUTPUT_CHARS = 20_000;
    static final int COMMAND_TIMEOUT_SECONDS = 120;

    record Result(String text, boolean isError) {
        static Result error(String text) { return new Result(text, true); }
    }

    /** Decides whether a risky action may run. */
    interface Approver { boolean allow(String tool, String details); }

    private interface Action { String run(Map<String, String> input) throws Exception; }

    private record Entry(Tool definition, List<String> params, boolean needsApproval, Action action) {}

    private final Path root;
    private Approver approver;
    private final Map<String, Entry> entries = new LinkedHashMap<>(); // fixed order keeps the prompt cache valid
    private final Map<Path, String> lastRead = new HashMap<>();

    private Tools(Path root, Approver approver) throws IOException {
        this.root = root.toRealPath();
        this.approver = approver;
    }

    /** Only looks, never changes anything. Used by subagents. */
    static Tools readOnly(Path root) throws IOException {
        Tools t = new Tools(root, (tool, details) -> false);
        t.add("list_files", "List all files under a directory. Use '.' for the workspace root.",
                List.of("path"), false, t::listFiles);
        t.add("read_file", "Read a text file. Paths are relative to the workspace.",
                List.of("path"), false, t::readFile);
        return t;
    }

    /** Everything: the read-only tools plus the ones that act. */
    static Tools full(Path root, Approver approver, Function<String, String> subagent) throws IOException {
        Tools t = readOnly(root);
        t.approver = approver;
        t.add("write_file", "Create a file, or replace all of its content. Read an existing file first.",
                List.of("path", "content"), true, t::writeFile);
        t.add("edit_file", "Replace old_text with new_text in a file. Read the file first. "
                        + "old_text must match exactly and occur exactly once.",
                List.of("path", "old_text", "new_text"), true, t::editFile);
        t.add("run_command", "Run a shell command in the workspace. Use it for tests, search (grep), and for "
                        + "filtering big outputs with a pipe or small script so that you only see what matters.",
                List.of("command"), true, t::runCommand);
        t.add("remember", "Save one short fact that will be useful in future conversations.",
                List.of("fact"), false, t::remember);
        t.add("delegate", "Give a self-contained research task to a subagent that can only list and read files. "
                        + "It cannot see this conversation, so include all needed context. Returns its summary. "
                        + "Use it when a task needs reading many files.",
                List.of("task"), false, in -> subagent.apply(in.get("task")));
        return t;
    }

    private void add(String name, String description, List<String> params, boolean needsApproval, Action action) {
        var properties = Tool.InputSchema.Properties.builder();
        params.forEach(p -> properties.putAdditionalProperty(p, JsonValue.from(Map.of("type", "string"))));
        Tool definition = Tool.builder().name(name).description(description)
                .inputSchema(Tool.InputSchema.builder().properties(properties.build()).required(params).build())
                .build();
        entries.put(name, new Entry(definition, params, needsApproval, action));
    }

    List<Tool> definitions() {
        return entries.values().stream().map(Entry::definition).toList();
    }

    void forgetReads() {
        lastRead.clear();
    }

    /** Errors are returned to the model, not thrown, so that it can correct itself. */
    Result run(String name, JsonValue rawInput) {
        Entry tool = entries.get(name);
        if (tool == null) return Result.error("Unknown tool: " + name);
        try {
            Map<String, String> input = new LinkedHashMap<>();
            Map<?, ?> raw = rawInput.convert(Map.class);
            for (String param : tool.params()) {
                if (raw == null || !(raw.get(param) instanceof String value)) {
                    return Result.error("Missing text parameter: " + param);
                }
                input.put(param, value);
            }
            System.out.println("  [tool] " + name + " " + shorten(input.values().iterator().next()));
            if (tool.needsApproval() && !approver.allow(name, describe(input))) {
                return Result.error("The user denied this action. Do not retry it; ask or choose another way.");
            }
            return new Result(truncate(tool.action().run(input)), false);
        } catch (Exception e) {
            return Result.error(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    // ---- tool implementations ----

    private String listFiles(Map<String, String> in) throws IOException {
        try (var paths = Files.walk(resolve(in.get("path")))) {
            String list = paths.filter(Files::isRegularFile)
                    .map(p -> root.relativize(p).toString())
                    .filter(p -> !p.startsWith(".git/") && !p.startsWith("target/"))
                    .sorted().collect(Collectors.joining("\n"));
            return list.isEmpty() ? "(no files)" : list;
        }
    }

    private String readFile(Map<String, String> in) throws IOException {
        Path file = resolve(in.get("path"));
        String content = Files.readString(file);
        lastRead.put(file, content);
        return content.isEmpty() ? "(empty file)" : content;
    }

    private String writeFile(Map<String, String> in) throws IOException {
        Path file = resolve(in.get("path"));
        if (Files.exists(file)) requireFresh(file);
        Files.createDirectories(file.getParent());
        save(file, in.get("content"));
        return "Written.";
    }

    private String editFile(Map<String, String> in) throws IOException {
        Path file = resolve(in.get("path"));
        String content = requireFresh(file);
        String old = in.get("old_text");
        int at = old.isEmpty() ? -1 : content.indexOf(old);
        if (at < 0) throw new IllegalArgumentException("old_text was not found");
        if (content.indexOf(old, at + 1) >= 0) throw new IllegalArgumentException("old_text occurs more than once; include more context");
        save(file, content.substring(0, at) + in.get("new_text") + content.substring(at + old.length()));
        return "Edited.";
    }

    private String runCommand(Map<String, String> in) throws Exception {
        Path out = Files.createTempFile("harness", ".out");
        try {
            var builder = new ProcessBuilder("sh", "-c", in.get("command"))
                    .directory(root.toFile())
                    .redirectErrorStream(true)
                    .redirectInput(new java.io.File("/dev/null"))
                    .redirectOutput(out.toFile());
            // Commands written by the model have no business seeing your credentials.
            builder.environment().keySet().removeIf(k -> k.startsWith("ANTHROPIC_"));
            Process process = builder.start();
            boolean finished = process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
            String status = finished ? "exit code " + process.exitValue() : "killed after " + COMMAND_TIMEOUT_SECONDS + "s";
            return status + "\n" + new String(Files.readAllBytes(out));
        } finally {
            Files.deleteIfExists(out);
        }
    }

    private String remember(Map<String, String> in) throws IOException {
        Path memory = resolve(Prompt.MEMORY);
        Files.createDirectories(memory.getParent());
        Files.writeString(memory, "- " + in.get("fact").replace("\n", " ") + "\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        return "Saved.";
    }

    // ---- safety helpers ----

    /** File tools must stay inside the workspace, even through ".." or a symbolic link. */
    private Path resolve(String path) throws IOException {
        Path target = root.resolve(path).normalize();
        Path existing = target;
        while (!Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) existing = existing.getParent();
        if (!target.startsWith(root) || !existing.toRealPath().startsWith(root)) {
            throw new SecurityException("Path is outside the workspace: " + path);
        }
        return target;
    }

    /** Staleness check: refuse to change a file the model has not seen in its current form. */
    private String requireFresh(Path file) throws IOException {
        String current = Files.readString(file);
        if (!current.equals(lastRead.get(file))) {
            throw new IllegalStateException("File was not read yet or changed since; read it first");
        }
        return current;
    }

    private void save(Path file, String content) throws IOException {
        Files.writeString(file, content);
        lastRead.put(file, content);
    }

    /** Keep the start and the end: errors are usually at the end of a log. */
    static String truncate(String s) {
        if (s.length() <= MAX_OUTPUT_CHARS) return s;
        int half = MAX_OUTPUT_CHARS / 2;
        return s.substring(0, half) + "\n... [" + (s.length() - MAX_OUTPUT_CHARS)
                + " characters removed; narrow it down with grep or sed] ...\n" + s.substring(s.length() - half);
    }

    private static String describe(Map<String, String> input) {
        return input.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue()).collect(Collectors.joining("\n"));
    }

    private static String shorten(String s) {
        String line = s.replace('\n', ' ');
        return line.length() <= 100 ? line : line.substring(0, 100) + "...";
    }
}
