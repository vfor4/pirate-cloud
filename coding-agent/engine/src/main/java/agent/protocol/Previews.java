package agent.protocol;

import agent.tools.Preview;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

final class Previews {

    private Previews() {}

    static JsonNode toJson(Preview preview) {
        var json = JsonNodeFactory.instance.objectNode();
        return switch (preview) {
            case Preview.Edit edit -> json.put("kind", "edit").put("path", edit.path())
                    .put("before", edit.before()).put("after", edit.after());
            case Preview.Command command -> json.put("kind", "command").put("command", command.command())
                    .put("cwd", command.folder());
            case Preview.Other other -> json.put("kind", "other").put("text", other.text());
        };
    }
}
