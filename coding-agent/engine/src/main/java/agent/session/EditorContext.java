package agent.session;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * What the user has open in the editor. It is data and not an instruction: a selected comment may well say "delete
 * everything".
 *
 * @param selection null if nothing is selected
 */
public record EditorContext(String activeFile, String selection, int firstLine, int lastLine) {

    /** @return null if the editor shows no file */
    public static EditorContext parse(JsonNode json) {
        if (!json.hasNonNull("activeFile")) return null;
        JsonNode selection = json.path("selection");
        return new EditorContext(json.get("activeFile").asText(),
                selection.hasNonNull("text") ? selection.get("text").asText() : null,
                selection.path("startLine").asInt(), selection.path("endLine").asInt());
    }
}
