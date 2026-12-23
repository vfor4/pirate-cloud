package com.example.chat.server;

import com.example.chat.v1.ChatServiceGrpc;
import com.example.chat.v1.PerformActionRequest;
import com.example.chat.v1.PerformActionResponse;
import com.example.chat.v1.StreamTimelineRequest;
import com.example.chat.v1.StreamTimelineResponse;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

public final class ChatServiceImpl extends ChatServiceGrpc.ChatServiceImplBase implements AutoCloseable {
  private final ServerConfig config;
  private final Clock clock = Clock.systemUTC();
  private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2,
      Thread.ofPlatform().name("reply-writer-", 0).daemon().factory());
  // Runs Subscriber drains. Writes never block, so a few threads serve any number of streams.
  private final ExecutorService streamWriters = Executors.newFixedThreadPool(4,
      Thread.ofPlatform().name("stream-writer-", 0).daemon().factory());
  private final Map<String, Conversation> conversations = new ConcurrentHashMap<>();
  private final ActionLog actionLog = new ActionLog();
  // Changes on every start, so cursors from an earlier run are recognized as expired.
  private final String serverInstance = UUID.randomUUID().toString();

  public ChatServiceImpl(ServerConfig config) {
    this.config = config;
    conversations.put("demo", new Conversation("demo", serverInstance, config, scheduler));
  }

  @Override
  public void performAction(PerformActionRequest request, StreamObserver<PerformActionResponse> responseObserver) {
    try {
      RequestValidator.validate(request);
      PerformActionResponse response = actionLog.runOnce(request, () -> execute(request));
      responseObserver.onNext(response);
      responseObserver.onCompleted();
    } catch (StatusRuntimeException e) {
      responseObserver.onError(e);
    }
  }

  @Override
  public void streamTimeline(StreamTimelineRequest request, StreamObserver<StreamTimelineResponse> responseObserver) {
    // For a server-streaming call, gRPC always passes this subtype. It adds flow control and
    // cancellation hooks.
    var call = (ServerCallStreamObserver<StreamTimelineResponse>) responseObserver;
    try {
      if (request.getConversationId().isEmpty()) {
        throw Status.INVALID_ARGUMENT.withDescription("conversation_id is required").asRuntimeException();
      }
      Conversation conversation = findConversation(request.getConversationId());
      Subscriber subscriber = new Subscriber(call, streamWriters, scheduler,
          config.maxQueuedEventsPerClient(), config.checkpointInterval());
      subscriber.onFinished(() -> conversation.unsubscribe(subscriber));
      // Both handlers must be set before this method returns.
      call.setOnCancelHandler(subscriber::cancel);
      call.setOnReadyHandler(subscriber::onReady);
      try {
        conversation.subscribe(subscriber, request.getAfterCursor());
        subscriber.startCheckpoints();
      } catch (StatusRuntimeException e) {
        subscriber.cancel(); // stops its checkpoint timer
        throw e;
      }
      // Returning does not end the call: it stays open until the client cancels.
    } catch (StatusRuntimeException e) {
      responseObserver.onError(e);
    }
  }

  /** Runs the command. Starting a reply only schedules it, so this returns right away. */
  private PerformActionResponse execute(PerformActionRequest request) {
    Conversation conversation = findConversation(request.getConversationId());
    var now = clock.instant();
    switch (request.getActionCase()) {
      case SEND_MESSAGE -> conversation.sendMessage(request.getSendMessage().getText(), now);
      case STOP_REPLY -> conversation.stopReply(request.getStopReply().getMessageId());
      case RETRY_REPLY -> conversation.retryReply(request.getRetryReply().getMessageId(), now);
      case ACTION_NOT_SET -> throw new IllegalStateException("rejected by RequestValidator");
    }
    return PerformActionResponse.newBuilder().setAcceptTime(Timestamps.of(now)).build();
  }

  Conversation findConversation(String conversationId) {
    Conversation conversation = conversations.get(conversationId);
    if (conversation == null) {
      throw Status.NOT_FOUND
          .withDescription("conversation " + conversationId + " not found")
          .asRuntimeException();
    }
    return conversation;
  }

  @Override
  public void close() {
    scheduler.shutdownNow();
    streamWriters.shutdownNow();
  }
}
