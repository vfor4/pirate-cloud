package agent.tools;

import agent.loop.CancelToken;
import agent.permission.Workspace;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class GlobTool implements Tool {

    static final int MAX_FILES = 200;

    private static final ToolSpec SPEC = ToolSpec.of("Glob", """
            Finds files by name and returns their paths, sorted.

            Use it to see how a project is built up, or to find a file when you know part of its name. It does not \
            look inside files, use Grep for that.

            Patterns: * matches inside one folder, ** matches any number of folders, {a,b} matches a or b. A pattern \
            without a slash matches the file name in every folder. Examples: *Controller.java, src/main/**/*.java, \
            **/*.{yml,yaml}

            Files ignored by git are left out. At most %d paths are returned.""".formatted(MAX_FILES), """
            {"type": "object", "required": ["pattern"], "additionalProperties": false, "properties": {
              "pattern": {"type": "string", "description": "File pattern, relative to path"},
              "path": {"type": "string", "description": "Folder to search in. Default: the whole workspace"}}}""");

    private final Workspace workspace;
    private final ProjectFiles files;

    public GlobTool(Workspace workspace, ProjectFiles files) {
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
        String folder = workspace.display(workspace.resolve(input.path("path").asText(".")));
        return Proposal.reading(folder, input.get("pattern").asText() + " in " + folder);
    }

    @Override
    public ToolOutcome run(JsonNode input, CancelToken cancel) throws Exception {
        Path folder = workspace.resolve(input.path("path").asText("."));
        if (!Files.isDirectory(folder)) {
            return ToolOutcome.error(workspace.display(folder) + " is not a folder.");
        }
        var pattern = new GlobPattern(input.get("pattern").asText());
        List<String> found = files.list(folder).stream()
                .filter(file -> pattern.matches(folder.relativize(file).toString().replace('\\', '/')))
                .map(workspace::display)
                .toList();
        if (found.isEmpty()) {
            return ToolOutcome.ok("No files match. Files ignored by git are not searched. A wider pattern such as "
                    + "**/*.java may help.");
        }
        String text = String.join("\n", found.subList(0, Math.min(found.size(), MAX_FILES)));
        if (found.size() > MAX_FILES) {
            text += "\n[Showing " + MAX_FILES + " of " + found.size() + " files. Use a narrower pattern or a path.]";
        }
        return ToolOutcome.ok(text);
    }
}
