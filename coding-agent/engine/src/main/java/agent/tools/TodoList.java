package agent.tools;

import java.util.List;
import java.util.stream.Collectors;

/** The model's own plan for a longer task. It lives outside the conversation, so it survives a summary. */
public final class TodoList {

    public enum Status { PENDING, IN_PROGRESS, DONE }

    public record Item(String text, Status status) {}

    /** Hears about every change. */
    public interface Listener {
        void changed(List<Item> items);
    }

    private final Listener listener;
    private volatile List<Item> items = List.of();

    public TodoList(Listener listener) {
        this.listener = listener;
    }

    public List<Item> items() {
        return items;
    }

    public void set(List<Item> newItems) {
        items = List.copyOf(newItems);
        listener.changed(items);
    }

    public long openCount() {
        return items.stream().filter(item -> item.status() != Status.DONE).count();
    }

    /** For the model. Empty if there are no tasks. */
    public String asText() {
        return items.stream().map(item -> switch (item.status()) {
            case PENDING -> "[ ] ";
            case IN_PROGRESS -> "[>] ";
            case DONE -> "[x] ";
        } + item.text()).collect(Collectors.joining("\n"));
    }
}
