package com.example.chat.server;

import com.example.chat.v1.ContentBlock;
import com.example.chat.v1.Message;
import com.example.chat.v1.MessageRole;
import com.example.chat.v1.MessageStatus;
import com.example.chat.v1.TextContent;
import com.google.protobuf.Timestamp;
import java.time.Instant;
import java.util.UUID;

/**
 * A message as the server stores it. Mutable, so it is only touched while holding the lock of the
 * {@link Conversation} that owns it.
 */
final class MessageState {
  final String id = UUID.randomUUID().toString();
  final String parentId;
  final MessageRole role;
  final Timestamp createTime;
  // Each message has a single text block.
  final String blockId = "text-0";
  final StringBuilder text = new StringBuilder();
  MessageStatus status;

  private MessageState(String parentId, MessageRole role, MessageStatus status, Instant now) {
    this.parentId = parentId;
    this.role = role;
    this.status = status;
    this.createTime = Timestamps.of(now);
  }

  static MessageState user(String parentId, String text, Instant now) {
    MessageState m = new MessageState(parentId, MessageRole.MESSAGE_ROLE_USER,
        MessageStatus.MESSAGE_STATUS_COMPLETED, now);
    m.text.append(text);
    return m;
  }

  static MessageState assistant(String parentId, Instant now) {
    return new MessageState(parentId, MessageRole.MESSAGE_ROLE_ASSISTANT,
        MessageStatus.MESSAGE_STATUS_IN_PROGRESS, now);
  }

  Message toProto() {
    return Message.newBuilder()
        .setMessageId(id)
        .setParentMessageId(parentId)
        .setRole(role)
        .setStatus(status)
        .setCreateTime(createTime)
        .addBlocks(ContentBlock.newBuilder()
            .setBlockId(blockId)
            .setText(TextContent.newBuilder().setText(text.toString())))
        .build();
  }
}
