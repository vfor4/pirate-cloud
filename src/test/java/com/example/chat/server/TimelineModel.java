package com.example.chat.server;

import com.example.chat.v1.Message;
import com.example.chat.v1.MessageStatus;
import com.example.chat.v1.StreamTimelineResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a client would show, built only from events. It also checks the stream: every snapshot of
 * a message must match the text the client already built from earlier events. A lost or repeated
 * text_append would break that.
 */
final class TimelineModel {
  final Map<String, StringBuilder> text = new LinkedHashMap<>();
  final Map<String, MessageStatus> status = new LinkedHashMap<>();
  final List<String> problems = new ArrayList<>();

  void apply(StreamTimelineResponse event) {
    switch (event.getEventCase()) {
      case SNAPSHOT -> {
        for (Message m : event.getSnapshot().getMessagesList()) {
          String snapshotText = m.getBlocks(0).getText().getText();
          StringBuilder held = text.get(m.getMessageId());
          if (held != null && !held.toString().equals(snapshotText)) {
            problems.add("built \"" + held + "\" but snapshot says \"" + snapshotText + "\"");
          }
          text.put(m.getMessageId(), new StringBuilder(snapshotText));
          status.put(m.getMessageId(), m.getStatus());
        }
      }
      case TEXT_APPEND -> {
        StringBuilder held = text.get(event.getTextAppend().getMessageId());
        if (held == null) {
          problems.add("text_append for a message the client never saw");
        } else {
          held.append(event.getTextAppend().getText());
        }
      }
      default -> { } // clients ignore events they don't know
    }
  }

  String text(String messageId) {
    StringBuilder held = text.get(messageId);
    return held == null ? null : held.toString();
  }
}
