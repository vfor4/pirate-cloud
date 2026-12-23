package com.example.chat.server;

import com.example.chat.v1.PerformActionRequest;
import io.grpc.Status;
import java.util.regex.Pattern;

/** Checks the shape of a request. Anything wrong here is INVALID_ARGUMENT. */
final class RequestValidator {
  private static final Pattern UUID =
      Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
  static final int MAX_TEXT_LENGTH = 10_000;

  private RequestValidator() {}

  static void validate(PerformActionRequest request) {
    require(!request.getConversationId().isEmpty(), "conversation_id is required");
    require(UUID.matcher(request.getActionId()).matches(), "action_id must be a UUID");

    switch (request.getActionCase()) {
      case SEND_MESSAGE -> {
        var action = request.getSendMessage();
        String text = action.getText();
        // Counted in code points, so an emoji is one character, not two.
        int length = text.codePointCount(0, text.length());
        require(!text.isBlank() && length <= MAX_TEXT_LENGTH, "text must be 1 to 10,000 characters");
        if (action.hasTemperature()) {
          float t = action.getTemperature();
          require(t >= 0f && t <= 1f, "temperature must be from 0.0 to 1.0");
        }
      }
      case STOP_REPLY -> require(!request.getStopReply().getMessageId().isEmpty(),
          "stop_reply.message_id is required");
      case RETRY_REPLY -> require(!request.getRetryReply().getMessageId().isEmpty(),
          "retry_reply.message_id is required");
      case ACTION_NOT_SET -> throw invalid("an action is required");
    }
  }

  private static void require(boolean condition, String message) {
    if (!condition) {
      throw invalid(message);
    }
  }

  private static RuntimeException invalid(String message) {
    return Status.INVALID_ARGUMENT.withDescription(message).asRuntimeException();
  }
}
