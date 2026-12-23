package com.example.chat.server;

import static com.example.chat.server.TestServer.await;
import static com.example.chat.server.TestServer.send;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.chat.v1.Message;
import com.example.chat.v1.MessageStatus;
import com.example.chat.v1.StreamTimelineRequest;
import com.example.chat.v1.StreamTimelineResponse;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

class ResumeTest {

  private static long sequence(StreamTimelineResponse event) {
    return Cursor.decode(event.getCursor()).sequence();
  }

  private static String text(Message message) {
    return message.getBlocks(0).getText().getText();
  }

  private static boolean isCompleted(Conversation conversation, int index) {
    List<Message> messages = conversation.messages();
    return messages.size() > index && messages.get(index).getStatus() == MessageStatus.MESSAGE_STATUS_COMPLETED;
  }

  @Test
  void disconnectMidReplyAndResumeLosesAndRepeatsNothing() throws Exception {
    try (TestServer server = new TestServer(ServerConfig.defaults().withReplyTick(Duration.ofMillis(5), 1))) {
      Conversation conversation = server.service.findConversation("demo");
      TimelineRecorder before = TimelineRecorder.watch(server.async, "demo");
      await("subscribed", () -> conversation.subscriberCount() == 1);

      server.blocking.performAction(send("hello"));
      await("some text", () -> before.events().stream().filter(StreamTimelineResponse::hasTextAppend).count() >= 3);
      before.cancel();
      await("disconnected", () -> conversation.subscriberCount() == 0);
      String saved = before.lastCursor();

      // Events keep happening while the client is away; resume after some of them.
      await("more happened", () -> conversation.headCursor() != null
          && Cursor.decode(conversation.headCursor()).sequence() > Cursor.decode(saved).sequence() + 2);
      TimelineRecorder after = TimelineRecorder.resume(server.async, "demo", saved);
      await("reply finished", () -> isCompleted(conversation, 1));
      Message truth = conversation.messages().get(1);
      await("caught up",
          () -> combined(before, after).status.get(truth.getMessageId()) == MessageStatus.MESSAGE_STATUS_COMPLETED);

      List<StreamTimelineResponse> resumed = after.events();
      assertEquals(Cursor.decode(saved).sequence() + 1, sequence(resumed.get(0)), "no gap after the saved cursor");
      for (int i = 1; i < resumed.size(); i++) {
        assertEquals(sequence(resumed.get(i - 1)) + 1, sequence(resumed.get(i)));
      }

      TimelineModel model = combined(before, after);
      assertEquals(List.of(), model.problems);
      assertEquals(text(truth), model.text(truth.getMessageId()));
    }
  }

  /** What a client shows after applying the events of both connections, in order. */
  private static TimelineModel combined(TimelineRecorder first, TimelineRecorder second) {
    TimelineModel model = new TimelineModel();
    first.events().forEach(model::apply);
    second.events().forEach(model::apply);
    return model;
  }

  @Test
  void resumingAtTheLatestCursorSendsOnlyNewEvents() throws Exception {
    try (TestServer server = new TestServer(TestServer.fastConfig())) {
      Conversation conversation = server.service.findConversation("demo");
      server.blocking.performAction(send("first"));
      await("first reply", () -> isCompleted(conversation, 1));

      TimelineRecorder client = TimelineRecorder.resume(server.async, "demo", conversation.headCursor());
      await("subscribed", () -> conversation.subscriberCount() == 1);
      assertEquals(List.of(), client.events());

      server.blocking.performAction(send("second"));
      await("second reply", () -> isCompleted(conversation, 3));
      await("client saw it", () -> client.model().status.size() == 2
          && client.model().status.values().stream().allMatch(s -> s == MessageStatus.MESSAGE_STATUS_COMPLETED));
      // Only the two new messages, never the first exchange.
      assertEquals(2, client.model().text.size());
    }
  }

  @Test
  void slowClientThatWasCutOffRecoversWithASnapshot() throws Exception {
    ServerConfig config = ServerConfig.defaults().withReplyTick(Duration.ofMillis(5), 1).withQueueAndHistory(10, 5);
    try (TestServer server = new TestServer(config)) {
      Conversation conversation = server.service.findConversation("demo");
      TimelineRecorder slow = TimelineRecorder.watch(server.async, "demo", true);
      await("subscribed", () -> conversation.subscriberCount() == 1);

      server.blocking.performAction(send("hello"));
      await("cut off", () -> conversation.subscriberCount() == 0);
      slow.request(100);
      await("told", () -> slow.errorCode() != null);
      assertEquals(Status.Code.UNAVAILABLE, slow.errorCode());

      // It was cut off for being more than 10 events behind, and only 5 are kept, so its cursor
      // has expired. The proto says what to do: start again with an empty cursor.
      assertEquals(Status.Code.OUT_OF_RANGE, resumeError(server, slow.lastCursor()));
      TimelineRecorder fresh = TimelineRecorder.watch(server.async, "demo");
      await("reply finished", () -> isCompleted(conversation, 1));
      Message truth = conversation.messages().get(1);
      await("caught up", () -> fresh.model().status.get(truth.getMessageId()) == MessageStatus.MESSAGE_STATUS_COMPLETED);
      assertEquals(text(truth), fresh.model().text(truth.getMessageId()));
      assertEquals(List.of(), fresh.model().problems);
    }
  }

  // --- Cursor errors ------------------------------------------------------------------------

  private static Status.Code resumeError(TestServer server, String cursor) {
    var request = StreamTimelineRequest.newBuilder().setConversationId("demo").setAfterCursor(cursor).build();
    StatusRuntimeException e = assertThrows(StatusRuntimeException.class,
        () -> server.blocking.streamTimeline(request).hasNext());
    return e.getStatus().getCode();
  }

  @Test
  void expiredCursorIsOutOfRange() throws Exception {
    ServerConfig config = TestServer.fastConfig().withQueueAndHistory(20, 5);
    try (TestServer server = new TestServer(config)) {
      Conversation conversation = server.service.findConversation("demo");
      String atStart = conversation.headCursor();
      server.blocking.performAction(send("hello"));
      await("reply finished", () -> isCompleted(conversation, 1));
      long head = Cursor.decode(conversation.headCursor()).sequence();
      assertTrue(head > 5, "more events than the history keeps");

      assertEquals(Status.Code.OUT_OF_RANGE, resumeError(server, atStart));

      // The oldest cursor still usable is the one just before the oldest kept event.
      String oldestUsable = new Cursor(Cursor.decode(atStart).serverInstance(), head - 5, "demo").encode();
      String tooOld = new Cursor(Cursor.decode(atStart).serverInstance(), head - 6, "demo").encode();
      assertEquals(Status.Code.OUT_OF_RANGE, resumeError(server, tooOld));
      TimelineRecorder client = TimelineRecorder.resume(server.async, "demo", oldestUsable);
      await("got the 5 kept events", () -> client.events().size() == 5);
      assertEquals(head, sequence(client.events().get(4)));
    }
  }

  @Test
  void cursorFromAnEarlierServerRunIsOutOfRange() throws Exception {
    String oldCursor;
    try (TestServer first = new TestServer(TestServer.fastConfig())) {
      oldCursor = first.service.findConversation("demo").headCursor();
    }
    try (TestServer restarted = new TestServer(TestServer.fastConfig())) {
      assertEquals(Status.Code.OUT_OF_RANGE, resumeError(restarted, oldCursor));
    }
  }

  @Test
  void malformedCursorIsInvalidArgument() throws Exception {
    try (TestServer server = new TestServer(TestServer.fastConfig())) {
      String good = server.service.findConversation("demo").headCursor();
      String instance = Cursor.decode(good).serverInstance();
      String notOurs = Base64.getUrlEncoder().encodeToString("hello".getBytes(StandardCharsets.UTF_8));

      List<String> bad = new ArrayList<>(List.of(
          "%%%not-base64%%%",
          notOurs,
          new Cursor(instance, 99, "demo").encode(),           // ahead of the latest event
          new Cursor(instance, 0, "other-conversation").encode()));
      for (String cursor : bad) {
        assertEquals(Status.Code.INVALID_ARGUMENT, resumeError(server, cursor), cursor);
      }
    }
  }

  // --- Checkpoints --------------------------------------------------------------------------

  @Test
  void checkpointAfterQuietPeriodCountsEventsSent() throws Exception {
    ServerConfig config = ServerConfig.defaults()
        .withReplyTick(Duration.ofMillis(5), 1)
        .withCheckpointInterval(Duration.ofMillis(100));
    try (TestServer server = new TestServer(config)) {
      Conversation conversation = server.service.findConversation("demo");
      TimelineRecorder client = TimelineRecorder.watch(server.async, "demo");
      await("first checkpoint", () -> client.events().size() >= 2);

      StreamTimelineResponse checkpoint = client.events().get(1);
      assertTrue(checkpoint.hasCheckpoint());
      assertEquals("", checkpoint.getCursor());
      assertEquals(1, checkpoint.getCheckpoint().getSentEventCount()); // the snapshot

      server.blocking.performAction(send("hello"));
      await("reply finished", () -> isCompleted(conversation, 1));
      int countBefore = client.events().size();
      await("checkpoint after the reply", () -> client.events().size() > countBefore
          && client.events().get(client.events().size() - 1).hasCheckpoint());

      List<StreamTimelineResponse> events = client.events();
      long withCursor = events.stream().filter(e -> !e.getCursor().isEmpty()).count();
      assertEquals(withCursor, events.get(events.size() - 1).getCheckpoint().getSentEventCount());

      // Events arrived every 5 ms during the reply, so no checkpoint was needed in between.
      int firstAppend = indexOf(events, StreamTimelineResponse::hasTextAppend);
      for (int i = firstAppend; i < events.size() - 1; i++) {
        assertFalse(events.get(i).hasCheckpoint(), "checkpoint while busy at event " + i);
      }
    }
  }

  private static int indexOf(List<StreamTimelineResponse> events, java.util.function.Predicate<StreamTimelineResponse> test) {
    for (int i = 0; i < events.size(); i++) {
      if (test.test(events.get(i))) {
        return i;
      }
    }
    return -1;
  }
}
