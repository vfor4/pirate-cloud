package agent.tools;

import agent.loop.CancelToken;
import agent.permission.Workspace;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

public final class ReadTool implements Tool {

    static final int DEFAULT_LINES = 1_000;
    static final int MAX_CHARS = 25_000;
    static final int MAX_LINE_CHARS = 1_000;

    private static final ToolSpec SPEC = ToolSpec.of("Read", """
            Reads one text file and returns it with line numbers.

            Use it when you know which file you need. To find a file by name use Glob, to find text inside files use \
            Grep. For a long file, find the interesting line with Grep first and then read only that part.

            Limits: at most %d lines or about %d characters per call. If there is more, the result says which offset \
            to use next. The line numbers are not part of the file. Binary files, folders and files with secrets \
            cannot be read.""".formatted(DEFAULT_LINES, MAX_CHARS), """
            {"type": "object", "required": ["path"], "additionalProperties": false, "properties": {
              "path": {"type": "string", "description": "File path, relative to the workspace"},
              "offset": {"type": "integer", "description": "First line to read, counted from 1. Default: 1"},
              "limit": {"type": "integer", "description": "How many lines to read. Default: 1000"}}}""");

    private final Workspace workspace;
    private final ReadLog readLog;

    public ReadTool(Workspace workspace, ReadLog readLog) {
        this.workspace = workspace;
        this.readLog = readLog;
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
        String name = workspace.display(workspace.resolveReadable(input.get("path").asText()));
        return Proposal.reading(name, name);
    }

    @Override
    public ToolOutcome run(JsonNode input, CancelToken cancel) throws IOException {
        Path file = workspace.resolveReadable(input.get("path").asText());
        String name = workspace.display(file);
        int offset = input.path("offset").asInt(1);
        int limit = Math.min(input.path("limit").asInt(DEFAULT_LINES), DEFAULT_LINES);
        if (offset < 1 || limit < 1) return ToolOutcome.error("offset and limit must be at least 1.");
        if (Files.isDirectory(file)) return ToolOutcome.error(name + " is a folder. Use Glob to list its files.");
        if (!Files.exists(file)) {
            return ToolOutcome.error("There is no file " + name + ". Use Glob to find it, for example with the "
                    + "pattern **/" + file.getFileName() + ".");
        }

        var text = new StringBuilder();
        MessageDigest digest = TextFiles.newDigest();
        int lineNumber = 0;
        int lastShown = 0;
        boolean full = false;
        try (BufferedReader reader = TextFiles.openIfText(file, digest)) {
            if (reader == null) {
                return ToolOutcome.error(name + " is a binary file (" + Files.size(file) + " bytes). It cannot be "
                        + "shown as text.");
            }
            for (String line; (line = reader.readLine()) != null; ) {
                if (cancel.isCancelled()) return ToolOutcome.error("Cancelled by the user.");
                lineNumber++; // we go on counting after the last shown line, to tell the model how long the file is
                if (lineNumber < offset || full) continue;
                text.append("%6d\t%s\n".formatted(lineNumber, TextFiles.shorten(line, MAX_LINE_CHARS)));
                lastShown = lineNumber;
                full = lastShown - offset + 1 >= limit || text.length() >= MAX_CHARS;
            }
        }
        readLog.sawLines(file, TextFiles.hash(digest), offset, lastShown, lineNumber);
        if (lineNumber == 0) return ToolOutcome.ok("(" + name + " is empty)");
        if (lastShown == 0) {
            return ToolOutcome.error(name + " has only " + lineNumber + " lines, so offset " + offset
                    + " is after its end.");
        }
        if (lastShown < lineNumber) {
            text.append("[Lines %d-%d of %d. Use offset=%d to read on.]"
                    .formatted(offset, lastShown, lineNumber, lastShown + 1));
        }
        return ToolOutcome.ok(text.toString());
    }
}
