package agent.tools;

import agent.loop.CancelToken;
import com.fasterxml.jackson.databind.JsonNode;

/** The input was already checked against the schema. An exception becomes an error result for the model. */
public interface Tool {
    ToolSpec spec();

    Access access();

    /**
     * Says what the call would do, without doing it. Fails if it could not work anyway, so that nobody is asked to
     * approve something impossible.
     */
    Proposal propose(JsonNode input) throws Exception;

    /** Does it. Must check again what may have changed since {@link #propose}: the user may think for an hour. */
    ToolOutcome run(JsonNode input, CancelToken cancel) throws Exception;
}
