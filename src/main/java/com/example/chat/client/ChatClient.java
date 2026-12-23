package com.example.chat.client;

import com.example.chat.v1.ChatServiceGrpc;
import com.example.chat.v1.PerformActionRequest;
import com.example.chat.v1.RetryReplyAction;
import com.example.chat.v1.SendMessageAction;
import com.example.chat.v1.StopReplyAction;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** A terminal chat client. Usage: ChatClient [host:port] [conversation-id] */
public final class ChatClient {
  private static final int MAX_ATTEMPTS = 3;

  public static void main(String[] args) throws Exception {
    String target = args.length > 0 ? args[0] : "localhost:50051";
    String conversationId = args.length > 1 ? args[1] : "demo";

    ManagedChannel channel = Grpc.newChannelBuilder(target, InsecureChannelCredentials.create()).build();
    var blocking = ChatServiceGrpc.newBlockingStub(channel);
    TimelineView view = new TimelineView(System.out);
    TimelineWatcher watcher = new TimelineWatcher(ChatServiceGrpc.newStub(channel), conversationId, view, view::printLine);

    System.out.println("Type a message and press Enter. Commands: /stop  /retry  /quit");
    watcher.start();

    BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    String line;
    while ((line = input.readLine()) != null) {
      line = line.strip();
      if (line.isEmpty()) {
        continue;
      }
      if (line.equals("/quit")) {
        break;
      }
      PerformActionRequest request = toRequest(line, conversationId, view);
      if (request != null) {
        perform(blocking, request, view);
      }
    }

    watcher.stop();
    channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
  }

  /** Turns one line of input into a command, or returns null if there is nothing to send. */
  private static PerformActionRequest toRequest(String line, String conversationId, TimelineView view) {
    var request = PerformActionRequest.newBuilder()
        .setConversationId(conversationId)
        .setActionId(UUID.randomUUID().toString()); // one per command, kept across retries

    if (line.equals("/stop") || line.equals("/retry")) {
      String replyId = view.latestAssistantId();
      if (replyId == null) {
        view.printLine("[there is no reply yet]");
        return null;
      }
      if (line.equals("/stop")) {
        request.setStopReply(StopReplyAction.newBuilder().setMessageId(replyId));
      } else {
        request.setRetryReply(RetryReplyAction.newBuilder().setMessageId(replyId));
      }
    } else if (line.startsWith("/")) {
      view.printLine("[unknown command " + line + "; use /stop, /retry or /quit]");
      return null;
    } else {
      request.setSendMessage(SendMessageAction.newBuilder().setText(line));
    }
    return request.build();
  }

  /**
   * Sends a command. The result shows up through the stream, so only errors are printed here.
   *
   * <p>If the network fails we cannot know whether the server got the command. Sending the same
   * request again, with the same action_id, is safe: the server runs it at most once.
   */
  private static void perform(ChatServiceGrpc.ChatServiceBlockingStub stub, PerformActionRequest request,
      TimelineView view) throws InterruptedException {
    for (int attempt = 1; ; attempt++) {
      try {
        stub.withDeadlineAfter(5, TimeUnit.SECONDS).performAction(request);
        return;
      } catch (StatusRuntimeException e) {
        Status.Code code = e.getStatus().getCode();
        boolean mightHaveFailedOnTheWay = code == Status.Code.UNAVAILABLE || code == Status.Code.DEADLINE_EXCEEDED;
        if (!mightHaveFailedOnTheWay || attempt == MAX_ATTEMPTS) {
          view.printLine("[" + code + ": " + e.getStatus().getDescription() + "]");
          return;
        }
        Thread.sleep(500L * attempt);
      }
    }
  }
}
