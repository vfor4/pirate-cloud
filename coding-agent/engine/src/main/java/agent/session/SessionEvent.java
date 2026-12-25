package agent.session;

import agent.llm.Usage;
import agent.tools.TodoList;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonTypeName;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** One line of the transcript. Playing all of them again in order leads to the same session. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(SessionEvent.Opened.class), @JsonSubTypes.Type(SessionEvent.TurnStarted.class),
    @JsonSubTypes.Type(SessionEvent.Appended.class), @JsonSubTypes.Type(SessionEvent.Compacted.class),
    @JsonSubTypes.Type(SessionEvent.Rewound.class), @JsonSubTypes.Type(SessionEvent.Cleared.class),
    @JsonSubTypes.Type(SessionEvent.Used.class), @JsonSubTypes.Type(SessionEvent.TodosChanged.class),
    @JsonSubTypes.Type(SessionEvent.CopySaved.class), @JsonSubTypes.Type(SessionEvent.FileWritten.class)
})
public sealed interface SessionEvent {

    /**
     * The program started or resumed this session.
     *
     * @param fingerprint of model, system prompt and tools. Thinking blocks are only valid as long as it is the same.
     */
    @JsonTypeName("opened")
    record Opened(String time, String workspace, String fingerprint) implements SessionEvent {}

    @JsonTypeName("turn")
    record TurnStarted(String text) implements SessionEvent {}

    @JsonTypeName("message")
    record Appended(JsonNode message) implements SessionEvent {}

    /** The history was replaced by a summary. The old messages stay above in the transcript. */
    @JsonTypeName("compacted")
    record Compacted(JsonNode start) implements SessionEvent {}

    @JsonTypeName("rewound")
    record Rewound(int number) implements SessionEvent {}

    @JsonTypeName("cleared")
    record Cleared() implements SessionEvent {}

    @JsonTypeName("usage")
    record Used(Usage usage) implements SessionEvent {}

    @JsonTypeName("todos")
    record TodosChanged(List<TodoList.Item> items) implements SessionEvent {}

    /** @param copy name of the copy, or null if the file did not exist before */
    @JsonTypeName("copy")
    record CopySaved(String file, String copy) implements SessionEvent {}

    @JsonTypeName("file")
    record FileWritten(String file, String hash) implements SessionEvent {}
}
