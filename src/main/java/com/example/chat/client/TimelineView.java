package com.example.chat.client;

import com.example.chat.v1.Message;
import com.example.chat.v1.MessageRole;
import com.example.chat.v1.MessageStatus;
import com.example.chat.v1.StreamTimelineResponse;
import com.example.chat.v1.TextAppend;
import java.io.PrintStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The conversation as this client knows it, built only from events, and printed as it changes.
 * Streamed text is printed in place, so the reply appears word by word.
 */
final class TimelineView {
  private final PrintStream out;
  private final Map<String, Message> messages = new LinkedHashMap<>();
  private final Map<String, StringBuilder> text = new LinkedHashMap<>();
  // The assistant message whose text is being printed on the current line, if any.
  private String streamingId;

  TimelineView(PrintStream out) {
    this.out = out;
  }

  synchronized void apply(StreamTimelineResponse event) {
    switch (event.getEventCase()) {
      case SNAPSHOT -> event.getSnapshot().getMessagesList().forEach(this::applyMessage);
      case TEXT_APPEND -> applyAppend(event.getTextAppend());
      default -> { } // ignore events this client does not know
    }
  }

  /** The newest assistant message, which /stop and /retry act on. */
  synchronized String latestAssistantId() {
    String latest = null;
    for (Message m : messages.values()) {
      if (m.getRole() == MessageRole.MESSAGE_ROLE_ASSISTANT) {
        latest = m.getMessageId();
      }
    }
    return latest;
  }

  /**
   * Prints a status line. If a reply is streaming, its line is ended first and printed again
   * below, so the status never lands in the middle of the reply text.
   */
  synchronized void printLine(String line) {
    if (streamingId != null) {
      out.println();
    }
    out.println(line);
    if (streamingId != null) {
      out.print("assistant: " + text.get(streamingId));
    }
    out.flush();
  }

  private void applyMessage(Message m) {
    String newText = m.getBlocksCount() == 0 ? "" : m.getBlocks(0).getText().getText();
    Message old = messages.put(m.getMessageId(), m);
    StringBuilder held = text.put(m.getMessageId(), new StringBuilder(newText));

    if (old == null) {
      endStreamingLine();
      if (m.getRole() == MessageRole.MESSAGE_ROLE_USER) {
        out.println("you: " + newText);
      } else {
        out.print("assistant: " + newText);
        if (m.getStatus() == MessageStatus.MESSAGE_STATUS_IN_PROGRESS) {
          streamingId = m.getMessageId();
        } else {
          out.println(statusSuffix(m));
        }
      }
    } else if (m.getMessageId().equals(streamingId)) {
      // The snapshot is the truth. Normally it matches what was streamed; if not, show it again.
      if (!held.toString().equals(newText)) {
        if (newText.startsWith(held.toString())) {
          out.print(newText.substring(held.length()));
        } else {
          out.print("\n(corrected) assistant: " + newText);
        }
      }
      if (m.getStatus() != MessageStatus.MESSAGE_STATUS_IN_PROGRESS) {
        out.println(statusSuffix(m));
        streamingId = null;
      }
    } else if (!old.equals(m)) {
      // Changed while we were not watching it, for example during a reconnect.
      endStreamingLine();
      out.println("assistant (updated): " + newText + statusSuffix(m));
    }
    out.flush();
  }

  private void applyAppend(TextAppend append) {
    StringBuilder held = text.get(append.getMessageId());
    if (held == null) {
      return; // a snapshot always comes first; this cannot happen with a correct server
    }
    held.append(append.getText());
    if (append.getMessageId().equals(streamingId)) {
      out.print(append.getText());
      out.flush();
    }
  }

  private void endStreamingLine() {
    if (streamingId != null) {
      out.println();
      streamingId = null;
    }
  }

  private static String statusSuffix(Message m) {
    return switch (m.getStatus()) {
      case MESSAGE_STATUS_STOPPED -> " [stopped]";
      case MESSAGE_STATUS_FAILED -> " [failed]";
      case MESSAGE_STATUS_IN_PROGRESS -> " [writing...]";
      default -> "";
    };
  }
}
