package com.example.chat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.chat.v1.ChatServiceGrpc;
import com.example.chat.v1.PerformActionRequest;
import com.example.chat.v1.SendMessageAction;
import io.grpc.MethodDescriptor.MethodType;
import org.junit.jupiter.api.Test;

class GeneratedCodeTest {

  @Test
  void serviceHasBothMethods() {
    assertEquals(MethodType.UNARY, ChatServiceGrpc.getPerformActionMethod().getType());
    assertEquals(MethodType.SERVER_STREAMING, ChatServiceGrpc.getStreamTimelineMethod().getType());
  }

  @Test
  void messagesRoundTripThroughBytes() throws Exception {
    PerformActionRequest request = PerformActionRequest.newBuilder()
        .setConversationId("demo")
        .setActionId("a1")
        .setSendMessage(SendMessageAction.newBuilder().setText("hi").setTemperature(0f))
        .build();

    PerformActionRequest parsed = PerformActionRequest.parseFrom(request.toByteArray());

    assertEquals(request, parsed);
    // `optional` gives a has-method, so 0.0 can be told apart from "not set".
    assertEquals(true, parsed.getSendMessage().hasTemperature());
  }
}
