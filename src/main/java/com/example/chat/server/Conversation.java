package com.example.chat.server;

import com.example.chat.v1.Message;
import com.example.chat.v1.MessageRole;
import com.example.chat.v1.MessageStatus;
import com.example.chat.v1.Snapshot;
import com.example.chat.v1.StreamTimelineResponse;
import com.example.chat.v1.TextAppend;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * One conversation: its messages and the events that changed them.
 *
 * <p>Every method is synchronized. A change to the messages and the event that describes it
 * happen together under one lock, so the event order always matches the order of the changes.
 */
final class Conversation {
  private final String id;
  private final String serverInstance;
  private final ServerConfig config;
  private final ScheduledExecutorService scheduler;

  // Insertion order is display order.
  private final Map<String, MessageState> messages = new LinkedHashMap<>();
  private final Map<String, ScheduledFuture<?>> runningReplies = new HashMap<>();
  // The most recent events, oldest first. Their sequence numbers end at lastSequence.
  private final ArrayDeque<StreamTimelineResponse> history = new ArrayDeque<>();
  private final Set<Subscriber> subscribers = new LinkedHashSet<>();
  private long lastSequence;

  Conversation(String id, String serverInstance, ServerConfig config, ScheduledExecutorService scheduler) {
    this.id = id;
    this.serverInstance = serverInstance;
    this.config = config;
    this.scheduler = scheduler;
  }

  String id() {
    return id;
  }

  synchronized List<Message> messages() {
    return messages.values().stream().map(MessageState::toProto).toList();
  }

  synchronized String headCursor() {
    return cursorAt(lastSequence);
  }

  // --- Watching -----------------------------------------------------------------------------

  /**
   * Starts sending events to the subscriber. With an empty cursor it first gets a snapshot of
   * everything; with a cursor, the events after it, taken from the history.
   *
   * <p>Catching up and registering happen under the same lock that every emit holds, so no event
   * can slip in between: each one is sent exactly once, either while catching up or live.
   */
  synchronized void subscribe(Subscriber subscriber, String afterCursor) {
    List<StreamTimelineResponse> catchUp = afterCursor.isEmpty()
        ? List.of(snapshotOfEverything())
        : eventsAfter(Cursor.decode(afterCursor));
    for (StreamTimelineResponse event : catchUp) {
      // offer is false if the client already cancelled; then there is nothing to register.
      if (!subscriber.offer(event)) {
        return;
      }
    }
    subscribers.add(subscriber);
  }

  private StreamTimelineResponse snapshotOfEverything() {
    Snapshot.Builder snapshot = Snapshot.newBuilder();
    for (MessageState m : messages.values()) {
      snapshot.addMessages(m.toProto());
    }
    // The cursor of the latest event: resuming from here continues right after this snapshot.
    return StreamTimelineResponse.newBuilder().setCursor(cursorAt(lastSequence)).setSnapshot(snapshot).build();
  }

  private List<StreamTimelineResponse> eventsAfter(Cursor cursor) {
    if (!cursor.conversationId().equals(id)) {
      throw Status.INVALID_ARGUMENT.withDescription("after_cursor belongs to another conversation")
          .asRuntimeException();
    }
    if (!cursor.serverInstance().equals(serverInstance)) {
      throw Status.OUT_OF_RANGE.withDescription("after_cursor is from an earlier server run; "
          + "reconnect with an empty cursor").asRuntimeException();
    }
    if (cursor.sequence() > lastSequence) {
      throw Status.INVALID_ARGUMENT.withDescription("after_cursor is ahead of the latest event")
          .asRuntimeException();
    }
    long oldestKept = lastSequence - history.size() + 1;
    // The client needs event sequence+1 onwards; that one must still be in the history.
    if (cursor.sequence() + 1 < oldestKept) {
      throw Status.OUT_OF_RANGE.withDescription("after_cursor is too old; reconnect with an empty cursor")
          .asRuntimeException();
    }
    int skip = (int) (cursor.sequence() + 1 - oldestKept);
    return history.stream().skip(skip).toList();
  }

  private String cursorAt(long sequence) {
    return new Cursor(serverInstance, sequence, id).encode();
  }

  synchronized void unsubscribe(Subscriber subscriber) {
    subscribers.remove(subscriber);
  }

  synchronized int subscriberCount() {
    return subscribers.size();
  }

  // --- Commands. Each one checks state, changes it, and emits events. -------------------------

  synchronized void sendMessage(String text, Instant now) {
    requireNoReplyInProgress();
    MessageState user = MessageState.user(lastMessageId(), text, now);
    MessageState assistant = MessageState.assistant(user.id, now);
    messages.put(user.id, user);
    messages.put(assistant.id, assistant);
    emitSnapshot(user, assistant);
    startReply(assistant, CannedReplies.forMessage(text, 0));
  }

  synchronized void stopReply(String messageId) {
    MessageState message = findAssistantMessage(messageId);
    if (message.status != MessageStatus.MESSAGE_STATUS_IN_PROGRESS) {
      throw Status.FAILED_PRECONDITION
          .withDescription("message " + messageId + " is not in progress, it is " + message.status)
          .asRuntimeException();
    }
    finishReply(message, MessageStatus.MESSAGE_STATUS_STOPPED);
  }

  synchronized void retryReply(String messageId, Instant now) {
    MessageState original = findAssistantMessage(messageId);
    requireNoReplyInProgress();
    MessageState userMessage = messages.get(original.parentId);
    int previousReplies = (int) messages.values().stream()
        .filter(m -> m.parentId.equals(original.parentId))
        .count();

    MessageState retry = MessageState.assistant(original.parentId, now);
    messages.put(retry.id, retry);
    emitSnapshot(retry);
    startReply(retry, CannedReplies.forMessage(userMessage.text.toString(), previousReplies));
  }

  // --- Reply writing ------------------------------------------------------------------------

  private void startReply(MessageState message, String reply) {
    List<String> chunks = chunk(reply, config.wordsPerTick());
    long interval = config.replyTickInterval().toNanos();
    int[] next = {0};
    // The tick takes this object's lock, so it cannot run until startReply returns and the
    // future is stored, even when the interval is tiny.
    ScheduledFuture<?> future = scheduler.scheduleAtFixedRate(() -> {
      synchronized (this) {
        if (message.status != MessageStatus.MESSAGE_STATUS_IN_PROGRESS) {
          return; // stopped; finishReply already cancelled this task
        }
        String piece = chunks.get(next[0]++);
        message.text.append(piece);
        emit(StreamTimelineResponse.newBuilder().setTextAppend(TextAppend.newBuilder()
            .setMessageId(message.id)
            .setBlockId(message.blockId)
            .setText(piece)));
        if (next[0] == chunks.size()) {
          finishReply(message, MessageStatus.MESSAGE_STATUS_COMPLETED);
        }
      }
    }, interval, interval, TimeUnit.NANOSECONDS);
    runningReplies.put(message.id, future);
  }

  private void finishReply(MessageState message, MessageStatus status) {
    message.status = status;
    runningReplies.remove(message.id).cancel(false);
    emitSnapshot(message);
  }

  /** Splits text into pieces of a few words. Joined together, the pieces equal the text. */
  static List<String> chunk(String text, int wordsPerChunk) {
    String[] words = text.split(" ");
    List<String> chunks = new ArrayList<>();
    for (int i = 0; i < words.length; i += wordsPerChunk) {
      String piece = String.join(" ", List.of(words).subList(i, Math.min(i + wordsPerChunk, words.length)));
      boolean last = i + wordsPerChunk >= words.length;
      chunks.add(last ? piece : piece + " ");
    }
    return chunks;
  }

  // --- Events -------------------------------------------------------------------------------

  private void emitSnapshot(MessageState... changed) {
    Snapshot.Builder snapshot = Snapshot.newBuilder();
    for (MessageState m : changed) {
      snapshot.addMessages(m.toProto());
    }
    emit(StreamTimelineResponse.newBuilder().setSnapshot(snapshot));
  }

  private void emit(StreamTimelineResponse.Builder event) {
    lastSequence++;
    StreamTimelineResponse built = event.setCursor(cursorAt(lastSequence)).build();
    history.addLast(built);
    if (history.size() > config.historyLimit()) {
      history.removeFirst();
    }
    // offer never blocks; subscribers that are gone or too slow are dropped here.
    subscribers.removeIf(subscriber -> !subscriber.offer(built));
  }

  // --- Checks -------------------------------------------------------------------------------

  private MessageState findAssistantMessage(String messageId) {
    MessageState message = messages.get(messageId);
    if (message == null) {
      throw Status.NOT_FOUND.withDescription("message " + messageId + " not found").asRuntimeException();
    }
    if (message.role != MessageRole.MESSAGE_ROLE_ASSISTANT) {
      throw Status.INVALID_ARGUMENT
          .withDescription("message " + messageId + " is not an assistant message")
          .asRuntimeException();
    }
    return message;
  }

  private void requireNoReplyInProgress() throws StatusRuntimeException {
    if (!runningReplies.isEmpty()) {
      throw Status.FAILED_PRECONDITION
          .withDescription("a reply is still in progress; stop it first")
          .asRuntimeException();
    }
  }

  private String lastMessageId() {
    String last = "";
    for (String messageId : messages.keySet()) {
      last = messageId;
    }
    return last;
  }
}
