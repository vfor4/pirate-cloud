package com.example.chat.server;

import static org.junit.jupiter.api.Assertions.fail;

import com.example.chat.v1.ChatServiceGrpc;
import com.example.chat.v1.PerformActionRequest;
import com.example.chat.v1.RetryReplyAction;
import com.example.chat.v1.SendMessageAction;
import com.example.chat.v1.StopReplyAction;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** A real gRPC server and channel that talk in memory, without a network port. */
final class TestServer implements AutoCloseable {
  final ChatServiceImpl service;
  final ChatServiceGrpc.ChatServiceBlockingStub blocking;
  final ChatServiceGrpc.ChatServiceStub async;
  private final Server server;
  private final ManagedChannel channel;

  TestServer(ServerConfig config) throws IOException {
    String name = InProcessServerBuilder.generateName();
    service = new ChatServiceImpl(config);
    server = InProcessServerBuilder.forName(name).addService(service).build().start();
    channel = InProcessChannelBuilder.forName(name).build();
    blocking = ChatServiceGrpc.newBlockingStub(channel);
    async = ChatServiceGrpc.newStub(channel);
  }

  static ServerConfig fastConfig() {
    return ServerConfig.defaults().withReplyTick(Duration.ofMillis(2), 3);
  }

  @Override
  public void close() {
    channel.shutdownNow();
    server.shutdownNow();
    service.close();
  }

  // --- Request builders ---------------------------------------------------------------------

  static PerformActionRequest send(String text) {
    return PerformActionRequest.newBuilder()
        .setConversationId("demo")
        .setActionId(UUID.randomUUID().toString())
        .setSendMessage(SendMessageAction.newBuilder().setText(text))
        .build();
  }

  static PerformActionRequest stop(String messageId) {
    return PerformActionRequest.newBuilder()
        .setConversationId("demo")
        .setActionId(UUID.randomUUID().toString())
        .setStopReply(StopReplyAction.newBuilder().setMessageId(messageId))
        .build();
  }

  static PerformActionRequest retry(String messageId) {
    return PerformActionRequest.newBuilder()
        .setConversationId("demo")
        .setActionId(UUID.randomUUID().toString())
        .setRetryReply(RetryReplyAction.newBuilder().setMessageId(messageId))
        .build();
  }

  /** Polls in short steps instead of sleeping a fixed, long time. */
  static void await(String what, BooleanSupplier condition) {
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) {
        fail("timed out waiting for: " + what);
      }
      try {
        Thread.sleep(2);
      } catch (InterruptedException e) {
        throw new AssertionError(e);
      }
    }
  }
}
