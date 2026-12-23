package com.example.chat.server;

import io.grpc.Grpc;
import io.grpc.InsecureServerCredentials;
import io.grpc.Server;
import io.grpc.protobuf.services.ProtoReflectionServiceV1;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

public final class ChatServer {
  public static void main(String[] args) throws Exception {
    int port = Integer.getInteger("chat.port", 50051);
    ServerConfig config = ServerConfig.defaults().withCheckpointInterval(
        Duration.ofSeconds(Long.getLong("chat.checkpointSeconds", 15)));
    ChatServiceImpl service = new ChatServiceImpl(config);

    Server server = Grpc.newServerBuilderForPort(port, InsecureServerCredentials.create())
        .addService(service)
        .addService(ProtoReflectionServiceV1.newInstance())
        .build()
        .start();
    System.out.println("Chat server listening on port " + port
        + ", checkpoint every " + config.checkpointInterval().toSeconds() + " s of quiet");

    Runtime.getRuntime().addShutdownHook(new Thread(() -> {
      server.shutdown();
      try {
        server.awaitTermination(5, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      service.close();
    }));
    server.awaitTermination();
  }
}
