package com.example.chat.server;

import com.example.chat.v1.Checkpoint;
import com.example.chat.v1.StreamTimelineResponse;
import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * One open StreamTimeline call.
 *
 * <p>Events are put in a bounded queue by {@link #offer}, which never blocks, so a slow client
 * cannot hold up the conversation or other clients. A drain task moves them to the observer.
 *
 * <p>StreamObserver is not thread-safe, so only the drain task writes to it, and at most one
 * drain task exists at a time: {@code draining} is set when one is scheduled and cleared, under
 * the lock, only when it stops.
 *
 * <p>The drain writes only while {@code isReady()} is true, that is while gRPC's own send buffer
 * has room. Otherwise gRPC would buffer without limit. When the client catches up, gRPC calls the
 * on-ready handler, which starts a new drain.
 */
final class Subscriber {
  // Queued in place of a checkpoint; the drain fills in the count when it writes it.
  private static final StreamTimelineResponse CHECKPOINT_MARKER =
      StreamTimelineResponse.newBuilder().setCheckpoint(Checkpoint.getDefaultInstance()).build();

  private final ServerCallStreamObserver<StreamTimelineResponse> observer;
  private final Executor writer;
  private final ScheduledExecutorService timer;
  private final int maxQueuedEvents;
  private final long checkpointNanos;
  private volatile Runnable onFinished = () -> { };

  // Guards the fields below. Held only briefly and never while calling the observer.
  private final Object lock = new Object();
  private final ArrayDeque<StreamTimelineResponse> queue = new ArrayDeque<>();
  private boolean draining;
  private boolean closed;
  private Status pendingError;
  private long lastActivityNanos = System.nanoTime();
  private ScheduledFuture<?> checkpointTimer;

  // Only the drain task touches this, and only one drain runs at a time.
  private int sentEventCount;

  Subscriber(ServerCallStreamObserver<StreamTimelineResponse> observer, Executor writer,
      ScheduledExecutorService timer, int maxQueuedEvents, Duration checkpointInterval) {
    this.observer = observer;
    this.writer = writer;
    this.timer = timer;
    this.maxQueuedEvents = maxQueuedEvents;
    this.checkpointNanos = checkpointInterval.toNanos();
  }

  /** Call after the catch-up events are queued, so a checkpoint can never come before them. */
  void startCheckpoints() {
    scheduleCheckpoint(checkpointNanos);
  }

  /** Runs once when this subscriber ends for any reason, to unregister it. */
  void onFinished(Runnable callback) {
    this.onFinished = callback;
  }

  /**
   * Queues an event. Returns false when this subscriber is finished and should be dropped: the
   * client cancelled, or it fell too far behind.
   */
  boolean offer(StreamTimelineResponse event) {
    synchronized (lock) {
      if (closed || pendingError != null) {
        return false;
      }
      lastActivityNanos = System.nanoTime();
      if (queue.size() >= maxQueuedEvents) {
        // Too slow. Free the memory and end the call. The client reconnects; as it is further
        // behind than the history reaches, it will get OUT_OF_RANGE and start from a snapshot.
        queue.clear();
        pendingError = Status.UNAVAILABLE.withDescription(
            "client is too slow and fell " + maxQueuedEvents + " events behind; reconnect");
        scheduleDrain();
        return false;
      }
      queue.add(event);
      scheduleDrain();
      return true;
    }
  }

  /** Called by gRPC when the client has room again. */
  void onReady() {
    synchronized (lock) {
      scheduleDrain();
    }
  }

  /** Called by gRPC when the client disconnects or cancels. */
  void cancel() {
    synchronized (lock) {
      close();
    }
    onFinished.run();
  }

  private void close() {
    // Caller holds the lock.
    closed = true;
    queue.clear();
    if (checkpointTimer != null) {
      checkpointTimer.cancel(false);
    }
  }

  // --- Checkpoints --------------------------------------------------------------------------

  private void scheduleCheckpoint(long delayNanos) {
    synchronized (lock) {
      if (!closed && pendingError == null) {
        checkpointTimer = timer.schedule(this::checkpointIfQuiet, delayNanos, TimeUnit.NANOSECONDS);
      }
    }
  }

  /** Sends a checkpoint if nothing was queued for a whole interval, then checks again later. */
  private void checkpointIfQuiet() {
    long quietFor;
    synchronized (lock) {
      quietFor = System.nanoTime() - lastActivityNanos;
    }
    long remaining = checkpointNanos - quietFor;
    if (remaining <= 0) {
      offer(CHECKPOINT_MARKER); // counts as activity, so the next one is a full interval away
      remaining = checkpointNanos;
    }
    scheduleCheckpoint(remaining);
  }

  // --- Writing ------------------------------------------------------------------------------

  private void scheduleDrain() {
    // Caller holds the lock.
    if (!draining && !closed) {
      draining = true;
      writer.execute(this::drain);
    }
  }

  private void drain() {
    while (true) {
      StreamTimelineResponse next;
      Status error = null;
      synchronized (lock) {
        if (closed) {
          draining = false;
          return;
        }
        if (pendingError != null) {
          error = pendingError;
          close();
          next = null;
        } else if (queue.isEmpty() || !observer.isReady()) {
          draining = false;
          return;
        } else {
          next = queue.poll();
        }
      }
      try {
        if (error != null) {
          observer.onError(error.asRuntimeException());
          onFinished.run();
          return;
        }
        write(next);
      } catch (RuntimeException e) {
        // The call ended underneath us, for example a cancel racing with this write.
        cancel();
        return;
      }
    }
  }

  private void write(StreamTimelineResponse event) {
    if (event == CHECKPOINT_MARKER) {
      observer.onNext(StreamTimelineResponse.newBuilder()
          .setCheckpoint(Checkpoint.newBuilder().setSentEventCount(sentEventCount))
          .build());
      return;
    }
    observer.onNext(event);
    sentEventCount++; // every other event has a cursor
  }
}
