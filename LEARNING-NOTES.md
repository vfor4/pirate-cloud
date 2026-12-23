# Learning notes: how this project works

Personal study notes. Covered so far: the build, starting the server, a request's trip through
the server, and `StreamObserver`. The last section lists what to study next.

---

## 1. Building: `./mvnw verify`

### The simple picture: a recipe with numbered steps

Maven has a built-in list of steps, called **phases**, that every Java project goes through:

```
generate-sources → compile → test → package → verify
```

`./mvnw verify` means "do every step up to verify". `./mvnw compile` would stop after compile.

Each step is done by a worker, which is a **plugin**:

| Step (phase) | Worker (plugin goal) | Where the link comes from |
|---|---|---|
| generate-sources | `protobuf:generate` turns the .proto into Java | the pom's `<execution><goals><goal>generate</goal>`; the plugin itself says its phase is generate-sources |
| compile | `compiler:compile` | Maven's default for a jar project |
| test | `surefire:test` runs the 29 JUnit tests | Maven's default for a jar project |
| package | `jar:jar` builds target/mock-chat-1.0-SNAPSHOT.jar | Maven's default for a jar project |

Key facts:
- `<build><plugins>` is only a **list of plugins and their settings**. It does not say when
  they run, and their order in the file doesn't matter. The phases decide the order.
- The compiler and surefire entries in the pom only pin a `<version>`; Maven attaches them already.
- To see what really runs: `./mvnw -o verify -DskipTests` prints one `[INFO] --- plugin:version:goal`
  line per goal. `./mvnw help:effective-pom` shows every setting, defaults included.

### What `mvnw` is

`mvnw` is the **Maven Wrapper**. On the first run it downloads Maven 3.10.3 (the version is set in
`.mvn/wrapper/maven-wrapper.properties`), so you don't need Maven installed. Libraries are
downloaded into `~/.m2/repository`.

### Where the generated code goes

`src/main/proto/chat/v1/chat_service.proto` becomes Java in
`target/generated-sources/protobuf/com/example/chat/v1/`:

- `protoc` generates the message classes (`Message`, `PerformActionRequest`, …).
- `protoc-gen-grpc-java` generates `ChatServiceGrpc` (the server base class and client stubs).

Never edit generated files. Change the proto and rebuild.

---

## 2. The exec plugin: running server and client

```xml
<configuration><mainClass>...ChatServer</mainClass></configuration>          <!-- default -->
<execution><id>client</id>
  <configuration><mainClass>...ChatClient</mainClass></configuration>     <!-- named "client" -->
</execution>
```

| Command | What runs |
|---|---|
| `./mvnw exec:java` | the server (default settings) |
| `./mvnw exec:java@client` | the terminal client (`@client` picks the named settings) |
| `./mvnw verify` | the build only; the exec plugin does nothing |

- **Phase vs goal.** `verify` is a phase, so Maven runs the whole chain up to it. `exec:java` is a
  single goal (`plugin:goal`), so only that one runs.
- The exec plugin's `client` execution has no `<goals>`, so it never hooks into the build.
- `exec:java` does **not compile**. It runs whatever is already in `target/classes`. Build first
  (`./mvnw verify`), or do both: `./mvnw compile exec:java`.

---

## 3. Starting the server: `ChatServer.main()`

File: `src/main/java/com/example/chat/server/ChatServer.java`. Like opening a shop:

1. **Read the settings.** The port comes from `-Dchat.port` (default 50051) and the checkpoint
   interval from `-Dchat.checkpointSeconds` (default 15).
2. **Set up.** `new ChatServiceImpl(config)` creates:
   - the "demo" conversation (empty)
   - the action log, which stops a repeated `action_id` from running twice
   - a random ID for this server run, written into every cursor so old cursors are recognized
     after a restart
   - 2 scheduler threads (reply ticks every 100 ms, checkpoint timers)
   - 4 stream-writer threads (send events to clients)
3. **Open the door.** It builds the gRPC server with two services and calls `.start()`, which
   opens port 50051 (Netty):
   - `ChatServiceImpl`: our API (PerformAction, StreamTimeline)
   - `ProtoReflectionServiceV1`: lets grpcurl discover the API
4. **Print** "Chat server listening on port 50051…".
5. **Shutdown hook.** On Ctrl+C it stops accepting calls, waits up to 5 s for running ones, then
   stops the threads.
6. **`awaitTermination()`.** The main thread waits here. gRPC's own threads handle incoming calls.
   Without this, `main` would return and the program would exit.

---

## 4. A request at runtime (client sends "hello")

```
Client A                         Server                                   Client B
StreamTimeline(cursor="") ─────► Conversation.subscribe(): snapshot + register
◄──── snapshot ──────────────────┘                          ◄── (B does the same)

PerformAction(send_message,  ──► RequestValidator      (bad input → INVALID_ARGUMENT)
              action_id=U1)      ActionLog.runOnce(U1) (repeat → same response, no new work)
                                 Conversation.sendMessage():
                                   add user msg + assistant msg (IN_PROGRESS)
                                   emit snapshot → history + every subscriber
                                   schedule reply ticks
◄──── accept_time (immediately, does not wait for the reply)

every 100 ms: tick → 3 more words → emit text_append ──► A and B
last tick:    status COMPLETED   → emit snapshot     ──► A and B
```

How one event reaches a client:

```
emit() → Subscriber.offer() → bounded queue → one drain task (stream-writer thread)
       → observer.onNext(), only while observer.isReady()
queue full → that client is cut off with UNAVAILABLE; other clients are unaffected
```

---

## 5. `StreamObserver` in `ChatServiceImpl.streamTimeline`

```java
public void streamTimeline(StreamTimelineRequest request,
                           StreamObserver<StreamTimelineResponse> responseObserver)
```

- **gRPC passes it in**, one per call. It is your line back to that one client. The method
  signature comes from the generated `ChatServiceGrpc.ChatServiceImplBase`, which we override.
- Its methods:
  - `onNext(x)`: send a message; call it many times
  - `onError(status)`: end the call with an error code
  - `onCompleted()`: end the call normally
- On the server it is really a **`ServerCallStreamObserver`** (cast at line 54). That type adds:
  - `isReady()`: can the client take more right now?
  - `setOnCancelHandler`: runs when the client disconnects → `subscriber.cancel()`
  - `setOnReadyHandler`: runs when the client can take more again → `subscriber.onReady()`
- It is handed to a `Subscriber`, the **only** thing that writes to it. The writes are in
  `Subscriber.java`: `onNext` at lines ~191/196, `onError` at ~176, `isReady` at ~167.
- **Why that rule exists:** a `StreamObserver` is **not thread-safe**. Events come from many
  threads (reply ticks, other clients' actions, the checkpoint timer), so they go into a queue and
  one drain task writes them, one at a time.
- **`streamTimeline` returns at once, but the call stays open.** The Subscriber keeps the
  observer and keeps sending until the client disconnects.

---

## 6. How the classes fit together

```
ChatServer ──creates──► ChatServiceImpl ──owns──► Conversation("demo") ──holds──► MessageState
                            │                         │  history (last 1000 events)
                            ├─ RequestValidator        └─ Subscriber per open stream ──► client
                            ├─ ActionLog (idempotency)
                            └─ Cursor (encode/decode)
```

Suggested reading order:
1. `ChatServer.java`
2. `ChatServiceImpl.java`: `performAction`, then `streamTimeline`
3. `Conversation.java`: `sendMessage`, `emit`, `subscribe`, `eventsAfter`
4. `Subscriber.java`: `offer`, `drain`, `write`, checkpoints
5. `ActionLog.java`, `Cursor.java`, `RequestValidator.java`

---

## Next topics to study

- [ ] **`PerformAction` in detail.** How `ActionLog.runOnce` uses `putIfAbsent` + `CompletableFuture`
      so two identical requests arriving at the same moment run only once.
- [ ] **`Conversation.subscribe`.** Why taking the snapshot and registering under one lock means
      no event is lost or repeated.
- [ ] **`Subscriber`.** The queue, the single drain task, `isReady`/`onReady` (flow control), and
      cutting off slow clients.
- [ ] **Cursors and resume.** `Cursor.java`, `eventsAfter`, and when OUT_OF_RANGE / INVALID_ARGUMENT
      are returned.
- [ ] **Checkpoints.** The quiet timer and `sent_event_count`.
- [ ] **The terminal client.** `TimelineWatcher` (reconnect with growing delays) and `TimelineView`.
- [ ] **Tests.** `TestServer` (in-process gRPC), `TimelineRecorder`, `ResumeTest`.
- [ ] Try it live: README.md has grpcurl examples (`winget install fullstorydev.grpcurl`).
- [ ] Later: the React web client (planned: Envoy in Docker as the gRPC-Web proxy, Connect-ES, a
      `web/` folder).
