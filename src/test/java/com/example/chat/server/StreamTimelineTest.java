package com.example.chat.server;

import static com.example.chat.server.TestServer.await;
import static com.example.chat.server.TestServer.send;
import static com.example.chat.server.TestServer.stop;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.chat.v1.Message;
import com.example.chat.v1.MessageStatus;
import com.example.chat.v1.StreamTimelineRequest;
import com.example.chat.v1.StreamTimelineResponse;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class StreamTimelineTest {

  /** True once the recorder has seen a snapshot that finishes the assistant reply at this index. */
  private static boolean sawFinished(TimelineRecorder recorder, MessageStatus status) {
    return recorder.events().stream()
        .filter(StreamTimelineResponse::hasSnapshot)
        .flatMap(e -> e.getSnapshot().getMessagesList().stream())
        .anyMatch(m -> m.getStatus() == status && m.getRole() == com.example.chat.v1.MessageRole.MESSAGE_ROLE_ASSISTANT);
  }

  /** Cursors must be consecutive: a gap is a lost event, a repeat is a duplicate. */
  private static void assertConsecutiveCursors(List<StreamTimelineResponse> events) {
    long first = Cursor.decode(events.get(0).getCursor()).sequence();
    for (int i = 0; i < events.size(); i++) {
      assertEquals(first + i, Cursor.decode(events.get(i).getCursor()).sequence(), "event " + i);
    }
  }

  private static String text(Message message) {
    return message.getBlocks(0).getText().getText();
  }

  @Test
  void emptyConversationStartsWithEmptySnapshot() throws Exception {
    try (TestServer server = new TestServer(TestServer.fastConfig())) {
      TimelineRecorder client = TimelineRecorder.watch(server.async, "demo");
      await("first event", () -> !client.events().isEmpty());

      StreamTimelineResponse first = client.events().get(0);
      assertTrue(first.hasSnapshot());
      assertEquals(0, first.getSnapshot().getMessagesCount());
      assertEquals(0, Cursor.decode(first.getCursor()).sequence());
    }
  }

  @Test
  void appendedTextEqualsFinalSnapshot() throws Exception {
    try (TestServer server = new TestServer(TestServer.fastConfig())) {
      TimelineRecorder client = TimelineRecorder.watch(server.async, "demo");
      await("snapshot", () -> !client.events().isEmpty());
      server.blocking.performAction(send("hello"));
      await("reply finished", () -> sawFinished(client, MessageStatus.MESSAGE_STATUS_COMPLETED));

      List<StreamTimelineResponse> events = client.events();
      String replyId = events.get(1).getSnapshot().getMessages(1).getMessageId();
      StringBuilder appended = new StringBuilder();
      events.stream().filter(StreamTimelineResponse::hasTextAppend)
          .forEach(e -> appended.append(e.getTextAppend().getText()));
      Message last = events.get(events.size() - 1).getSnapshot().getMessages(0);

      assertEquals(replyId, last.getMessageId());
      assertEquals(text(last), appended.toString());
      assertEquals(CannedReplies.forMessage("hello", 0), appended.toString());
      assertConsecutiveCursors(events);
    }
  }

  @Test
  void twoClientsSeeTheSameEventsAndStopKeepsPartialText() throws Exception {
    try (TestServer server = new TestServer(ServerConfig.defaults().withReplyTick(Duration.ofMillis(10), 1))) {
      TimelineRecorder a = TimelineRecorder.watch(server.async, "demo");
      TimelineRecorder b = TimelineRecorder.watch(server.async, "demo");
      await("both subscribed", () -> server.service.findConversation("demo").subscriberCount() == 2);

      server.blocking.performAction(send("hello"));
      await("some text", () -> a.events().stream().filter(StreamTimelineResponse::hasTextAppend).count() >= 2);
      String replyId = a.events().get(1).getSnapshot().getMessages(1).getMessageId();
      server.blocking.performAction(stop(replyId));
      await("a saw stop", () -> sawFinished(a, MessageStatus.MESSAGE_STATUS_STOPPED));
      await("b saw stop", () -> sawFinished(b, MessageStatus.MESSAGE_STATUS_STOPPED));

      assertEquals(a.events(), b.events());
      TimelineModel model = a.model();
      assertEquals(List.of(), model.problems);
      String partial = model.text(replyId);
      String full = CannedReplies.forMessage("hello", 0);
      assertTrue(!partial.isEmpty() && full.startsWith(partial) && !partial.equals(full), partial);
      assertEquals(MessageStatus.MESSAGE_STATUS_STOPPED, model.status.get(replyId));
    }
  }

  @Test
  void clientsJoiningMidReplyLoseAndRepeatNothing() throws Exception {
    // A fast reply with one word per event, and clients joining at different moments during it.
    try (TestServer server = new TestServer(ServerConfig.defaults().withReplyTick(Duration.ofMillis(1), 1))) {
      server.blocking.performAction(send("race"));
      List<TimelineRecorder> clients = new ArrayList<>();
      for (int i = 0; i < 30; i++) {
        clients.add(TimelineRecorder.watch(server.async, "demo"));
        Thread.sleep(1);
      }
      Conversation conversation = server.service.findConversation("demo");
      await("reply finished", () -> conversation.messages().get(1).getStatus() == MessageStatus.MESSAGE_STATUS_COMPLETED);
      Message truth = conversation.messages().get(1);

      for (TimelineRecorder client : clients) {
        await("client caught up", () -> client.model().status.get(truth.getMessageId()) == MessageStatus.MESSAGE_STATUS_COMPLETED);
        assertEquals(List.of(), client.model().problems);
        assertConsecutiveCursors(client.events());
        assertEquals(text(truth), client.model().text(truth.getMessageId()));
      }
    }
  }

  @Test
  void disconnectCleansUpAndTheReplyContinues() throws Exception {
    try (TestServer server = new TestServer(ServerConfig.defaults().withReplyTick(Duration.ofMillis(5), 1))) {
      Conversation conversation = server.service.findConversation("demo");
      TimelineRecorder client = TimelineRecorder.watch(server.async, "demo");
      await("subscribed", () -> conversation.subscriberCount() == 1);

      server.blocking.performAction(send("hello"));
      await("some text", () -> client.events().stream().anyMatch(StreamTimelineResponse::hasTextAppend));
      client.cancel();

      await("server forgot the client", () -> conversation.subscriberCount() == 0);
      await("reply finished anyway",
          () -> conversation.messages().get(1).getStatus() == MessageStatus.MESSAGE_STATUS_COMPLETED);
      assertEquals(CannedReplies.forMessage("hello", 0), text(conversation.messages().get(1)));
    }
  }

  @Test
  void slowClientIsDroppedWithoutBlockingOthers() throws Exception {
    ServerConfig config = ServerConfig.defaults()
        // The reply is about 28 events: more than the slow client may queue, while the fast
        // client easily keeps up with one event every 5 ms.
        .withReplyTick(Duration.ofMillis(5), 1)
        .withQueueAndHistory(10, 5);
    try (TestServer server = new TestServer(config)) {
      Conversation conversation = server.service.findConversation("demo");
      // The slow client accepts the snapshot, then nothing more until we say so.
      TimelineRecorder slow = TimelineRecorder.watch(server.async, "demo", true);
      TimelineRecorder fast = TimelineRecorder.watch(server.async, "demo");
      await("both subscribed", () -> conversation.subscriberCount() == 2);

      server.blocking.performAction(send("hello"));

      await("fast client got the whole reply", () -> sawFinished(fast, MessageStatus.MESSAGE_STATUS_COMPLETED));
      assertEquals(List.of(), fast.model().problems);
      await("slow client dropped", () -> conversation.subscriberCount() == 1);

      // Once the slow client reads again, it learns it was cut off and must resume.
      slow.request(100);
      await("slow client told", () -> slow.errorCode() != null);
      assertEquals(Status.Code.UNAVAILABLE, slow.errorCode());
      assertEquals(1, slow.events().size()); // only the snapshot; its backlog was freed
    }
  }

  @Test
  void errorCodes() throws Exception {
    try (TestServer server = new TestServer(TestServer.fastConfig())) {
      assertEquals(Status.Code.INVALID_ARGUMENT, streamError(server, ""));
      assertEquals(Status.Code.NOT_FOUND, streamError(server, "no-such-conversation"));
    }
  }

  private static Status.Code streamError(TestServer server, String conversationId) {
    var request = StreamTimelineRequest.newBuilder().setConversationId(conversationId).build();
    // The blocking stub returns an iterator; the error surfaces on the first read.
    StatusRuntimeException e = assertThrows(StatusRuntimeException.class,
        () -> server.blocking.streamTimeline(request).hasNext());
    assertNotEquals(null, e.getStatus().getDescription());
    return e.getStatus().getCode();
  }
}
