package com.example.chat.server;

import io.grpc.Status;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * A position in one conversation's event history.
 *
 * <p>Clients see it only as an opaque string. It is Base64 so nobody is tempted to parse it, and
 * it carries the server instance, because this server keeps history in memory: after a restart
 * the sequence numbers start again, and an old cursor would point at the wrong events.
 */
record Cursor(String serverInstance, long sequence, String conversationId) {

  String encode() {
    String raw = serverInstance + ":" + sequence + ":" + conversationId;
    return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
  }

  /** Throws INVALID_ARGUMENT if the text is not a cursor this server could have made. */
  static Cursor decode(String text) {
    try {
      String raw = new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8);
      // The conversation ID comes last and may itself contain ':'.
      String[] parts = raw.split(":", 3);
      if (parts.length == 3) {
        long sequence = Long.parseLong(parts[1]);
        if (sequence >= 0 && !parts[0].isEmpty()) {
          return new Cursor(parts[0], sequence, parts[2]);
        }
      }
    } catch (IllegalArgumentException e) {
      // Not Base64 or not a number; falls through to the error below.
    }
    throw Status.INVALID_ARGUMENT.withDescription("after_cursor is malformed").asRuntimeException();
  }
}
