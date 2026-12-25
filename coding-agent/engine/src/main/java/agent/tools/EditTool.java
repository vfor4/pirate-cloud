package agent.tools;

import agent.loop.CancelToken;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class EditTool implements Tool {

    private static final ToolSpec SPEC = ToolSpec.of("Edit", """
            Changes a part of an existing file: replaces oldText with newText.

            Use it for every change to an existing file. Use Write only for new files or when nearly everything \
            changes.

            Rules: you must have read the file before. oldText must be exactly as in the file, including spaces and \
            indentation, but without the line numbers that Read shows. It must appear exactly once, so include a few \
            lines around the change if needed. Keep the change as small as possible. For several places, make several \
            calls. They run in order.""", """
            {"type": "object", "required": ["path", "oldText", "newText"], "additionalProperties": false, "properties": {
              "path": {"type": "string", "description": "File path, relative to the workspace"},
              "oldText": {"type": "string", "description": "The text to replace. Must appear exactly once"},
              "newText": {"type": "string", "description": "The new text. Empty to delete oldText"}}}""");

    private final FileChanges files;

    public EditTool(FileChanges files) {
        this.files = files;
    }

    @Override
    public ToolSpec spec() {
        return SPEC;
    }

    @Override
    public Access access() {
        return Access.EDIT;
    }

    @Override
    public Proposal propose(JsonNode input) throws IOException {
        return plan(input).toProposal();
    }

    @Override
    public ToolOutcome run(JsonNode input, CancelToken cancel) throws IOException {
        FileChanges.Change change = plan(input);
        files.save(change);
        return ToolOutcome.ok("Changed " + change.name() + ".");
    }

    private FileChanges.Change plan(JsonNode input) throws IOException {
        Path file = files.resolve(input.get("path").asText());
        String name = files.name(file);
        if (!Files.exists(file)) {
            throw new IOException("There is no file " + name + ". Use Glob to find it, or Write to create it.");
        }
        byte[] bytes = files.readKnown(file, false);
        String before = files.decode(file, bytes);
        String oldText = FileChanges.withLineEndsOf(before, input.get("oldText").asText());
        String newText = FileChanges.withLineEndsOf(before, input.get("newText").asText());

        if (oldText.isEmpty()) throw new IOException("oldText is empty. Give the text that should be replaced.");
        if (oldText.equals(newText)) throw new IOException("oldText and newText are the same, so nothing would change.");
        int count = count(before, oldText);
        if (count == 0) {
            throw new IOException("oldText was not found in " + name + ". It must match exactly, including spaces and "
                    + "indentation, and without line numbers. Read that part again and copy it.");
        }
        if (count > 1) {
            throw new IOException("oldText appears " + count + " times in " + name + ". Include more surrounding lines, "
                    + "so that it is clear which one you mean.");
        }
        FileChanges.refuseHiddenSecrets(oldText, newText);
        int at = before.indexOf(oldText);
        String after = before.substring(0, at) + newText + before.substring(at + oldText.length());
        return new FileChanges.Change(file, name, before.getBytes(StandardCharsets.UTF_8), after);
    }

    private static int count(String text, String part) {
        int count = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + 1)) count++;
        return count;
    }
}
