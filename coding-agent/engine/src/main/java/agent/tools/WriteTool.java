package agent.tools;

import agent.loop.CancelToken;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class WriteTool implements Tool {

    private static final ToolSpec SPEC = ToolSpec.of("Write", """
            Creates a file, or replaces the whole content of an existing one. Missing folders are created.

            Use it for new files. To change a part of an existing file use Edit: it is safer and shorter.

            Rules: give the complete content, because everything that was in the file is gone afterwards. An existing \
            file must have been read completely before.""", """
            {"type": "object", "required": ["path", "content"], "additionalProperties": false, "properties": {
              "path": {"type": "string", "description": "File path, relative to the workspace"},
              "content": {"type": "string", "description": "The complete new content"}}}""");

    private final FileChanges files;

    public WriteTool(FileChanges files) {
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
        return ToolOutcome.ok((change.before() == null ? "Created " : "Replaced ") + change.name() + ".");
    }

    private FileChanges.Change plan(JsonNode input) throws IOException {
        Path file = files.resolve(input.get("path").asText());
        String content = input.get("content").asText();
        if (!Files.exists(file)) {
            FileChanges.refuseHiddenSecrets("", content);
            return new FileChanges.Change(file, files.name(file), null, content);
        }
        byte[] bytes = files.readKnown(file, true);
        String before = files.decode(file, bytes);
        FileChanges.refuseHiddenSecrets(before, content);
        return new FileChanges.Change(file, files.name(file), bytes, FileChanges.withLineEndsOf(before, content));
    }
}
