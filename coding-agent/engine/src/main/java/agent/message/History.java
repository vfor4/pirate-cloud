package agent.message;

import java.util.ArrayList;
import java.util.List;

/**
 * The conversation so far. Messages can be added at the end and cut off from the end, but never edited, on purpose:
 * each thinking block is signed against everything before it, so changing an old message makes the API reject the
 * next request. An unchanged start also keeps the prompt cache valid.
 */
public final class History {

    private final List<Msg> messages = new ArrayList<>();

    public void append(Msg message) {
        messages.add(message);
    }

    /** Forgets everything after the first {@code size} messages. */
    public void cutTo(int size) {
        messages.subList(size, messages.size()).clear();
    }

    /** A copy, so a request that was already built does not change when the conversation continues. */
    public List<Msg> messages() {
        return List.copyOf(messages);
    }
}
