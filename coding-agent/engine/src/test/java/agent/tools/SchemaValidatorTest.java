package agent.tools;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class SchemaValidatorTest {

    private static final JsonNode SCHEMA = json("""
            {"type": "object", "required": ["path"], "properties": {
              "path": {"type": "string"},
              "limit": {"type": "integer"},
              "mode": {"type": "string", "enum": ["files", "lines"]}}}""");

    @Test
    void acceptsValidInput() {
        assertEquals(List.of(), check("{\"path\": \"a.txt\", \"limit\": 5, \"mode\": \"files\"}"));
    }

    @Test
    void namesTheMissingParameter() {
        assertEquals(List.of("Missing required parameter 'path'."), check("{}"));
    }

    @Test
    void listsKnownParametersForAnUnknownOne() {
        List<String> problems = check("{\"path\": \"a\", \"file\": \"b\"}");
        assertEquals(1, problems.size());
        assertTrue(problems.getFirst().contains("'file'") && problems.getFirst().contains("limit"));
    }

    @Test
    void rejectsWrongTypesAndValues() {
        assertEquals(1, check("{\"path\": 5}").size());
        assertEquals(1, check("{\"path\": \"a\", \"limit\": \"5\"}").size());
        assertEquals(1, check("{\"path\": \"a\", \"mode\": \"all\"}").size());
        assertEquals(1, check("[]").size());
    }

    private static List<String> check(String input) {
        return SchemaValidator.check(SCHEMA, json(input));
    }

    private static JsonNode json(String text) {
        try {
            return new ObjectMapper().readTree(text);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }
}
