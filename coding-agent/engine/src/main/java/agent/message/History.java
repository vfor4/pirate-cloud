package agent.message;

import java.util.ArrayList;
import java.util.List;

/**
 * The conversation so far. Messages can be added at the end, and the whole history can be replaced, but an old
 * message is never edited, on purpose: each thinking block is signed against everything before it, so changing an old
 * message makes the API reject the next request. An unchanged start also keeps the prompt cache valid.
 */
public final class History {

    /** Hears about changes, so that they can be written down. */
    public interface Listener {
        void appended(Msg message);

        void restarted(Msg.User start);

        Listener NONE = new Listener() {
            @Override
            public void appended(Msg message) {}

            @Override
            public void restarted(Msg.User start) {}
        };
    }

    private final Listener listener;
    private final List<Msg> messages = new ArrayList<>();

    public History(Listener listener) {
        this.listener = listener;
    }

    public void append(Msg message) {
        // A reminder must be followed by an answer. If the answer never came, for example after a cancel, the
        // reminder goes too. Nothing is signed against it yet, and the next request gets a new one.
        if (message instanceof Msg.User && !messages.isEmpty() && messages.getLast() instanceof Msg.Reminder) {
            messages.removeLast();
        }
        messages.add(message);
        listener.appended(message);
    }

    /** Forgets everything and starts again from this one message. Nothing old is sent again, so nothing can break. */
    public void restart(Msg.User start) {
        messages.clear();
        messages.add(start);
        listener.restarted(start);
    }

    /** Goes back to an earlier state. The listener is not told: whoever calls this knows why, and records that. */
    public void resetTo(List<Msg> earlier) {
        messages.clear();
        messages.addAll(earlier);
    }

    /** A copy, so a request that was already built does not change when the conversation continues. */
    public List<Msg> messages() {
        return List.copyOf(messages);
    }
}
