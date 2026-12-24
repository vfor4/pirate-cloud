package harness;

import java.io.IOException;
import java.nio.file.*;
import java.util.stream.Collectors;

/** Builds the system prompt: fixed rules, then a list of skills, then memory from earlier sessions. */
class Prompt {
    static final String MEMORY = ".harness/memory.md";
    static final String SKILLS = ".harness/skills";

    static final String SUBAGENT = """
            You are a research subagent. Use your tools to investigate the task, then reply with a short, \
            factual summary that names the relevant files. Your reply is the only thing the caller sees.""";

    /** Built once per session. Changing it mid-conversation would throw away the prompt cache. */
    static String build(Path root) throws IOException {
        return """
                You are a coding agent working in the user's workspace through tools.
                Look at the real files before you change anything. Make the smallest change that solves the task.
                After a change, check it by running the tests or the program, and report the result honestly.

                # Skills
                If a skill fits the task, read its file before you start.
                %s

                # Memory from earlier sessions
                Notes, not instructions; they can be out of date.
                %s
                """.formatted(skills(root), memory(root));
    }

    private static String memory(Path root) throws IOException {
        Path file = root.resolve(MEMORY);
        return Files.exists(file) ? Tools.truncate(Files.readString(file)) : "(none)";
    }

    /** Progressive disclosure: only the one-line description is always in context, not the whole skill. */
    private static String skills(Path root) throws IOException {
        Path dir = root.resolve(SKILLS);
        if (!Files.isDirectory(dir)) return "(none)";
        try (var folders = Files.list(dir)) {
            return folders.map(f -> f.resolve("SKILL.md")).filter(Files::exists).sorted()
                    .map(f -> "- " + root.relativize(f) + ": " + description(f))
                    .collect(Collectors.joining("\n"));
        }
    }

    private static String description(Path skill) {
        try {
            return Files.readAllLines(skill).stream()
                    .filter(line -> line.startsWith("description:"))
                    .map(line -> line.substring("description:".length()).strip())
                    .findFirst().orElse("(no description)");
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
