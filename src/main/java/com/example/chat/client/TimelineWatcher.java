package com.example.chat.client;

import com.example.chat.v1.ChatServiceGrpc;
import com.example.chat.v1.StreamTimelineRequest;
import com.example.chat.v1.StreamTimelineResponse;
import io.grpc.Status;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.ClientResponseObserver;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Keeps one StreamTimeline open, and reopens it after the last cursor when it breaks.
 *
 * <p>gRPC calls the observer methods of one call one at a time, never concurrently, and a new
 * call starts only after the old one ended. So the fields below are never touched by two threads
 * at once; volatile makes each write visible to the next thread that runs.
 */
final class TimelineWatcher {
  private static final long FIRST_DELAY_MILLIS = 500;
  private static final long MAX_DELAY_MILLIS = 10_000;

  private final ChatServiceGrpc.ChatServiceStub stub;
  private final String conversationId;
  private final TimelineView view;
  private final Consumer<String> statusLine;
  private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
      Thread.ofPlatform().name("reconnect").daemon().factory());

  private volatile String cursor = "";
  private volatile long delayMillis = FIRST_DELAY_MILLIS;
  private volatile boolean stopped;
  private volatile ClientCallStreamObserver<StreamTimelineRequest> currentCall;

  TimelineWatcher(ChatServiceGrpc.ChatServiceStub stub, String conversationId, TimelineView view,
      Consumer<String> statusLine) {
    this.stub = stub;
    this.conversationId = conversationId;
    this.view = view;
    this.statusLine = statusLine;
  }

  void start() {
    connect();
  }

  void stop() {
    stopped = true;
    var call = currentCall;
    if (call != null) {
      call.cancel("client quit", null);
    }
    timer.shutdownNow();
  }

  private void connect() {
    if (stopped) {
      return;
    }
    statusLine.accept(cursor.isEmpty() ? "[connecting]" : "[connecting, resuming after the last event]");
    var request = StreamTimelineRequest.newBuilder()
        .setConversationId(conversationId)
        .setAfterCursor(cursor)
        .build();
    stub.streamTimeline(request, new Connection());
  }

  private void reconnectLater(String reason) {
    if (stopped) {
      return;
    }
    long delay = delayMillis;
    // Wait longer after each failure, so a down server is not flooded with attempts.
    delayMillis = Math.min(delay * 2, MAX_DELAY_MILLIS);
    statusLine.accept("[reconnecting in " + delay + " ms: " + reason + "]");
    timer.schedule(this::connect, delay, TimeUnit.MILLISECONDS);
  }

  /** One attempt: one call to StreamTimeline. */
  private final class Connection implements ClientResponseObserver<StreamTimelineRequest, StreamTimelineResponse> {
    private int eventsReceived;
    private ClientCallStreamObserver<StreamTimelineRequest> call;

    @Override
    public void beforeStart(ClientCallStreamObserver<StreamTimelineRequest> requestStream) {
      call = requestStream;
      currentCall = requestStream;
    }

    @Override
    public void onNext(StreamTimelineResponse event) {
      if (eventsReceived == 0 && !event.hasCheckpoint()) {
        statusLine.accept("[live]");
        delayMillis = FIRST_DELAY_MILLIS; // healthy again
      }
      if (event.hasCheckpoint()) {
        if (event.getCheckpoint().getSentEventCount() != eventsReceived) {
          // Something got lost on the way. Our cursor is still right, so just resume from it.
          call.cancel("missed events", null);
        }
        return;
      }
      view.apply(event);
      eventsReceived++;
      cursor = event.getCursor(); // saved only after the event is applied
    }

    @Override
    public void onError(Throwable t) {
      if (stopped) {
        return;
      }
      Status status = Status.fromThrowable(t);
      boolean cursorRejected = status.getCode() == Status.Code.OUT_OF_RANGE
          || (status.getCode() == Status.Code.INVALID_ARGUMENT && !cursor.isEmpty());
      if (cursorRejected) {
        // The server is up but the cursor is no good any more. Start over with a full snapshot,
        // right away: there is nothing to wait for.
        statusLine.accept("[" + status.getCode() + ": reloading everything]");
        cursor = "";
        delayMillis = FIRST_DELAY_MILLIS;
        timer.execute(TimelineWatcher.this::connect);
      } else if (status.getCode() == Status.Code.NOT_FOUND || status.getCode() == Status.Code.INVALID_ARGUMENT) {
        // Trying again would fail the same way.
        statusLine.accept("[" + status.getCode() + ": " + status.getDescription() + "; not reconnecting]");
      } else {
        reconnectLater(status.getCode().toString());
      }
    }

    @Override
    public void onCompleted() {
      // The server never ends the stream on purpose, so treat this like a dropped connection.
      reconnectLater("stream ended");
    }
  }
}
