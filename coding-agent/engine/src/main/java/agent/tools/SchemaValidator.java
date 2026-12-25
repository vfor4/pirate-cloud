package agent.tools;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;

/**
 * Checks tool input before the tool runs. The model usually follows the schema, but nothing guarantees it. Checks
 * only the top level: typed, required and enum properties. That covers our own tools. An MCP server has to check the
 * rest itself.
 */
public final class SchemaValidator {

    private SchemaValidator() {}

    /** Problems in words the model can act on. Empty means valid. */
    public static List<String> check(JsonNode schema, JsonNode input) {
        if (input == null || !input.isObject()) return List.of("The input must be a JSON object.");
        List<String> problems = new ArrayList<>();
        JsonNode properties = schema.path("properties");
        // Strict unless the schema says otherwise, because an unknown name is nearly always a mistake of the model.
        JsonNode additional = schema.path("additionalProperties");
        boolean open = additional.isObject() || additional.asBoolean(false);

        for (JsonNode required : schema.path("required")) {
            if (!input.hasNonNull(required.asText())) {
                problems.add("Missing required parameter '" + required.asText() + "'.");
            }
        }
        input.fields().forEachRemaining(field -> {
            JsonNode property = properties.get(field.getKey());
            if (property == null && open) return;
            if (property == null) {
                List<String> known = new ArrayList<>();
                properties.fieldNames().forEachRemaining(known::add);
                problems.add("Unknown parameter '" + field.getKey() + "'. Known parameters: " + known + ".");
            } else if (!field.getValue().isNull()) {
                checkValue(field.getKey(), property, field.getValue(), problems);
            }
        });
        return problems;
    }

    private static void checkValue(String name, JsonNode property, JsonNode value, List<String> problems) {
        String type = property.path("type").asText();
        boolean matches = switch (type) {
            case "string" -> value.isTextual();
            case "integer" -> value.isIntegralNumber();
            case "number" -> value.isNumber();
            case "boolean" -> value.isBoolean();
            case "array" -> value.isArray();
            case "object" -> value.isObject();
            default -> true;
        };
        if (!matches) {
            problems.add("Parameter '" + name + "' must be of type " + type + ".");
            return;
        }
        JsonNode allowed = property.path("enum");
        if (allowed.isArray()) {
            for (JsonNode option : allowed) if (option.equals(value)) return;
            problems.add("Parameter '" + name + "' must be one of " + allowed + ".");
        }
    }
}
