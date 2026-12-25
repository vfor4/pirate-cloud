package agent.tools;

import agent.loop.CancelToken;
import com.fasterxml.jackson.databind.JsonNode;

public interface Tool {
    ToolSpec spec();

    Access access();

    /** The input was already checked against the schema. An exception becomes an error result for the model. */
    ToolOutcome run(JsonNode input, CancelToken cancel) throws Exception;
}
