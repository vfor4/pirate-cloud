package agent.message;

import java.util.ArrayList;
import java.util.List;

/**
 * The conversation so far. It has no method to edit or remove a message, on purpose: each thinking block is signed
 * against everything before it, so changing an old message makes the API reject the next request. An unchanged start
 * also keeps the prompt cache valid.
 */
public final class History {

    private final List<Msg> messages = new ArrayList<>();

    public void append(Msg message) {
        messages.add(message);
    }

    /** A copy, so a request that was already built does not change when the conversation continues. */
    public List<Msg> messages() {
        return List.copyOf(messages);
    }
}
