package com.example.chat.server;

import com.example.chat.v1.PerformActionRequest;
import com.example.chat.v1.PerformActionResponse;
import io.grpc.Status;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Remembers every action_id so a repeated request runs only once.
 *
 * <p>The first call for an action_id stores a future with putIfAbsent, which is atomic. Any
 * other call with the same ID, even one arriving at the same moment, finds that future and waits
 * for it instead of running the command again.
 *
 * <p>Kept forever, which is fine for a mock. A real server would expire entries after a day or so.
 */
final class ActionLog {
  private record Entry(PerformActionRequest request, CompletableFuture<PerformActionResponse> result) {}

  private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();

  PerformActionResponse runOnce(PerformActionRequest request, Supplier<PerformActionResponse> command) {
    Entry mine = new Entry(request, new CompletableFuture<>());
    Entry existing = entries.putIfAbsent(request.getActionId(), mine);

    if (existing != null) {
      // The whole request must match, so reusing an ID for another command is caught.
      if (!existing.request().equals(request)) {
        throw Status.ALREADY_EXISTS
            .withDescription("action_id " + request.getActionId() + " was used for a different command")
            .asRuntimeException();
      }
      try {
        return existing.result().join();
      } catch (CompletionException e) {
        throw (RuntimeException) e.getCause();
      }
    }

    try {
      PerformActionResponse response = command.get();
      mine.result().complete(response);
      return response;
    } catch (RuntimeException e) {
      // A rejected command is not recorded, so the client can fix the problem and try again.
      entries.remove(request.getActionId(), mine);
      mine.result().completeExceptionally(e);
      throw e;
    }
  }
}
