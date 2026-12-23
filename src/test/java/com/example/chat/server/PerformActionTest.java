package com.example.chat.server;

import static com.example.chat.server.TestServer.await;
import static com.example.chat.server.TestServer.retry;
import static com.example.chat.server.TestServer.send;
import static com.example.chat.server.TestServer.stop;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.chat.v1.Message;
import com.example.chat.v1.MessageRole;
import com.example.chat.v1.MessageStatus;
import com.example.chat.v1.PerformActionRequest;
import com.example.chat.v1.PerformActionResponse;
import com.example.chat.v1.SendMessageAction;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

class PerformActionTest {
  private TestServer server;

  @BeforeEach
  void start() throws Exception {
    server = new TestServer(TestServer.fastConfig());
  }

  @AfterEach
  void stopServer() {
    server.close();
  }

  private List<Message> messages() {
    return server.service.findConversation("demo").messages();
  }

  private static String text(Message message) {
    return message.getBlocks(0).getText().getText();
  }

  private void awaitStatus(int index, MessageStatus status) {
    await("message " + index + " is " + status,
        () -> messages().size() > index && messages().get(index).getStatus() == status);
  }

  @Test
  void sendMessageAddsUserMessageAndStreamsReplyToCompletion() {
    PerformActionResponse response = server.blocking.performAction(send("hello"));
    assertTrue(response.hasAcceptTime());

    awaitStatus(1, MessageStatus.MESSAGE_STATUS_COMPLETED);
    List<Message> messages = messages();
    Message user = messages.get(0);
    Message assistant = messages.get(1);
    assertEquals(MessageRole.MESSAGE_ROLE_USER, user.getRole());
    assertEquals("hello", text(user));
    assertEquals(user.getMessageId(), assistant.getParentMessageId());
    assertEquals(CannedReplies.forMessage("hello", 0), text(assistant));
  }

  @Test
  void performActionReturnsBeforeTheReplyIsWritten() throws Exception {
    // Slow ticks: the reply takes seconds, but the call must not wait for it.
    try (TestServer slow = new TestServer(ServerConfig.defaults().withReplyTick(Duration.ofSeconds(10), 3))) {
      slow.blocking.performAction(send("hi"));
      Message assistant = slow.service.findConversation("demo").messages().get(1);
      assertEquals(MessageStatus.MESSAGE_STATUS_IN_PROGRESS, assistant.getStatus());
      assertEquals("", text(assistant));
    }
  }

  @Test
  void duplicateActionIdRunsOnceAndReturnsOriginalResponse() {
    PerformActionRequest request = send("only once");
    PerformActionResponse first = server.blocking.performAction(request);
    PerformActionResponse second = server.blocking.performAction(request);

    assertEquals(first, second);
    assertEquals(2, messages().size()); // one user message, one reply
  }

  @Test
  void concurrentDuplicatesRunOnce() throws Exception {
    PerformActionRequest request = send("at the same time");
    int callers = 8;
    ExecutorService pool = Executors.newFixedThreadPool(callers);
    CountDownLatch go = new CountDownLatch(1);
    try {
      List<Future<PerformActionResponse>> results = new java.util.ArrayList<>();
      for (int i = 0; i < callers; i++) {
        results.add(pool.submit(() -> {
          go.await();
          return server.blocking.performAction(request);
        }));
      }
      go.countDown();
      PerformActionResponse first = results.get(0).get();
      for (Future<PerformActionResponse> result : results) {
        assertEquals(first, result.get());
      }
    } finally {
      pool.shutdownNow();
    }
    assertEquals(2, messages().size());
  }

  @Test
  void stopKeepsPartialText() throws Exception {
    try (TestServer slow = new TestServer(ServerConfig.defaults().withReplyTick(Duration.ofMillis(20), 1))) {
      slow.blocking.performAction(send("stop me"));
      Conversation conversation = slow.service.findConversation("demo");
      await("some text", () -> !text(conversation.messages().get(1)).isEmpty());

      String replyId = conversation.messages().get(1).getMessageId();
      slow.blocking.performAction(stop(replyId));
      String partial = text(conversation.messages().get(1));

      Thread.sleep(60); // three ticks: nothing more may be appended
      Message after = conversation.messages().get(1);
      assertEquals(MessageStatus.MESSAGE_STATUS_STOPPED, after.getStatus());
      assertEquals(partial, text(after));
      String full = CannedReplies.forMessage("stop me", 0);
      assertTrue(full.startsWith(partial) && !partial.equals(full), partial);
    }
  }

  @Test
  void retryAddsSiblingReplyAndKeepsTheOldOne() {
    server.blocking.performAction(send("hello"));
    awaitStatus(1, MessageStatus.MESSAGE_STATUS_COMPLETED);
    Message first = messages().get(1);

    server.blocking.performAction(retry(first.getMessageId()));
    awaitStatus(2, MessageStatus.MESSAGE_STATUS_COMPLETED);

    List<Message> messages = messages();
    assertEquals(3, messages.size());
    assertEquals(first, messages.get(1));
    Message second = messages.get(2);
    assertEquals(first.getParentMessageId(), second.getParentMessageId());
    assertNotEquals(text(first), text(second));
  }

  // --- Error codes --------------------------------------------------------------------------

  private void assertCode(Status.Code expected, PerformActionRequest request) {
    Executable call = () -> server.blocking.performAction(request);
    StatusRuntimeException e = assertThrows(StatusRuntimeException.class, call);
    assertEquals(expected, e.getStatus().getCode(), e.getStatus().getDescription());
  }

  @Test
  void invalidArgument() {
    assertCode(Status.Code.INVALID_ARGUMENT, send("x").toBuilder().clearConversationId().build());
    assertCode(Status.Code.INVALID_ARGUMENT, send("x").toBuilder().setActionId("not-a-uuid").build());
    assertCode(Status.Code.INVALID_ARGUMENT, send("x").toBuilder().clearAction().build());
    assertCode(Status.Code.INVALID_ARGUMENT, send(""));
    assertCode(Status.Code.INVALID_ARGUMENT, send("x".repeat(10_001)));
    assertCode(Status.Code.INVALID_ARGUMENT, send("x").toBuilder()
        .setSendMessage(SendMessageAction.newBuilder().setText("x").setTemperature(1.5f)).build());
    assertCode(Status.Code.INVALID_ARGUMENT, stop(""));
    assertCode(Status.Code.INVALID_ARGUMENT, retry(""));

    // A user message cannot be stopped or retried.
    server.blocking.performAction(send("hello"));
    assertCode(Status.Code.INVALID_ARGUMENT, retry(messages().get(0).getMessageId()));
  }

  @Test
  void maxLengthTextIsAccepted() {
    server.blocking.performAction(send("x".repeat(10_000)));
    assertEquals(2, messages().size());
  }

  @Test
  void notFound() {
    assertCode(Status.Code.NOT_FOUND, send("x").toBuilder().setConversationId("nope").build());
    assertCode(Status.Code.NOT_FOUND, stop("no-such-message"));
    assertCode(Status.Code.NOT_FOUND, retry("no-such-message"));
  }

  @Test
  void alreadyExists() {
    PerformActionRequest first = send("first");
    server.blocking.performAction(first);
    assertCode(Status.Code.ALREADY_EXISTS, send("different").toBuilder().setActionId(first.getActionId()).build());
  }

  @Test
  void failedPrecondition() throws Exception {
    try (TestServer slow = new TestServer(ServerConfig.defaults().withReplyTick(Duration.ofSeconds(10), 3))) {
      slow.blocking.performAction(send("first"));
      String replyId = slow.service.findConversation("demo").messages().get(1).getMessageId();
      Executable sendAgain = () -> slow.blocking.performAction(send("second"));
      Executable retryRunning = () -> slow.blocking.performAction(retry(replyId));
      assertEquals(Status.Code.FAILED_PRECONDITION,
          assertThrows(StatusRuntimeException.class, sendAgain).getStatus().getCode());
      assertEquals(Status.Code.FAILED_PRECONDITION,
          assertThrows(StatusRuntimeException.class, retryRunning).getStatus().getCode());

      slow.blocking.performAction(stop(replyId));
      Executable stopAgain = () -> slow.blocking.performAction(stop(replyId));
      assertEquals(Status.Code.FAILED_PRECONDITION,
          assertThrows(StatusRuntimeException.class, stopAgain).getStatus().getCode());
    }
  }

  @Test
  void rejectedActionIdCanBeUsedAgain() throws Exception {
    try (TestServer slow = new TestServer(ServerConfig.defaults().withReplyTick(Duration.ofSeconds(10), 3))) {
      slow.blocking.performAction(send("first"));
      PerformActionRequest blocked = send("second");
      assertThrows(StatusRuntimeException.class, () -> slow.blocking.performAction(blocked));

      String replyId = slow.service.findConversation("demo").messages().get(1).getMessageId();
      slow.blocking.performAction(stop(replyId));
      slow.blocking.performAction(blocked); // same action_id, now accepted
      assertEquals(4, slow.service.findConversation("demo").messages().size());
    }
  }

  @Test
  void chunksJoinBackToTheOriginalText() {
    String text = "one two three four five six seven";
    assertEquals(text, String.join("", Conversation.chunk(text, 3)));
    assertFalse(Conversation.chunk(text, 3).isEmpty());
  }
}
