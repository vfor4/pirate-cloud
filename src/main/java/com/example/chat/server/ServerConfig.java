package com.example.chat.server;

import java.time.Duration;

/** Settings for the mock server. Tests use small values so they run fast. */
public record ServerConfig(
    Duration replyTickInterval,
    int wordsPerTick,
    // How far a client may fall behind before it is disconnected.
    int maxQueuedEventsPerClient,
    // How many events each conversation keeps for clients that resume with a cursor.
    int historyLimit,
    // How long a stream may be quiet before the server sends a checkpoint.
    Duration checkpointInterval) {

  public ServerConfig {
    // A client resuming from the oldest cursor gets the whole history queued at once. If that did
    // not fit, it would be dropped as too slow, reconnect with the same cursor, and loop forever.
    if (maxQueuedEventsPerClient <= historyLimit) {
      throw new IllegalArgumentException("maxQueuedEventsPerClient must be larger than historyLimit");
    }
  }

  public static ServerConfig defaults() {
    return new ServerConfig(Duration.ofMillis(100), 3, 2000, 1000, Duration.ofSeconds(15));
  }

  public ServerConfig withReplyTick(Duration interval, int words) {
    return new ServerConfig(interval, words, maxQueuedEventsPerClient, historyLimit, checkpointInterval);
  }

  public ServerConfig withQueueAndHistory(int maxQueued, int history) {
    return new ServerConfig(replyTickInterval, wordsPerTick, maxQueued, history, checkpointInterval);
  }

  public ServerConfig withCheckpointInterval(Duration interval) {
    return new ServerConfig(replyTickInterval, wordsPerTick, maxQueuedEventsPerClient, historyLimit, interval);
  }
}
