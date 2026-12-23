package com.example.chat.server;

import com.example.chat.v1.ChatServiceGrpc;
import com.example.chat.v1.StreamTimelineRequest;
import com.example.chat.v1.StreamTimelineResponse;
import io.grpc.Status;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.ClientResponseObserver;
import java.util.ArrayList;
import java.util.List;

/** A test client for StreamTimeline that records every event it receives. */
final class TimelineRecorder implements ClientResponseObserver<StreamTimelineRequest, StreamTimelineResponse> {
  private final boolean manualFlowControl;
  private final List<StreamTimelineResponse> events = new ArrayList<>();
  private volatile ClientCallStreamObserver<StreamTimelineRequest> call;
  private volatile Throwable error;
  private volatile boolean completed;

  private TimelineRecorder(boolean manualFlowControl) {
    this.manualFlowControl = manualFlowControl;
  }

  static TimelineRecorder watch(ChatServiceGrpc.ChatServiceStub stub, String conversationId) {
    return watch(stub, conversationId, false);
  }

  /** With manual flow control the client accepts only the first event until {@link #request}. */
  static TimelineRecorder watch(ChatServiceGrpc.ChatServiceStub stub, String conversationId, boolean manualFlowControl) {
    return watch(stub, conversationId, "", manualFlowControl);
  }

  /** Resumes after the given cursor. */
  static TimelineRecorder resume(ChatServiceGrpc.ChatServiceStub stub, String conversationId, String cursor) {
    return watch(stub, conversationId, cursor, false);
  }

  private static TimelineRecorder watch(ChatServiceGrpc.ChatServiceStub stub, String conversationId,
      String cursor, boolean manualFlowControl) {
    TimelineRecorder recorder = new TimelineRecorder(manualFlowControl);
    var request = StreamTimelineRequest.newBuilder().setConversationId(conversationId).setAfterCursor(cursor).build();
    stub.streamTimeline(request, recorder);
    return recorder;
  }

  /** The cursor of the last event received that has one, as a client would save it. */
  String lastCursor() {
    List<StreamTimelineResponse> all = events();
    for (int i = all.size() - 1; i >= 0; i--) {
      if (!all.get(i).getCursor().isEmpty()) {
        return all.get(i).getCursor();
      }
    }
    return "";
  }

  @Override
  public void beforeStart(ClientCallStreamObserver<StreamTimelineRequest> requestStream) {
    call = requestStream;
    if (manualFlowControl) {
      requestStream.disableAutoRequestWithInitial(1);
    }
  }

  @Override
  public synchronized void onNext(StreamTimelineResponse event) {
    events.add(event);
  }

  @Override
  public void onError(Throwable t) {
    error = t;
  }

  @Override
  public void onCompleted() {
    completed = true;
  }

  synchronized List<StreamTimelineResponse> events() {
    return List.copyOf(events);
  }

  Status.Code errorCode() {
    return error == null ? null : Status.fromThrowable(error).getCode();
  }

  boolean completed() {
    return completed;
  }

  void request(int count) {
    call.request(count);
  }

  void cancel() {
    call.cancel("test disconnects", null);
  }

  /** Rebuilds the conversation from the events received so far. */
  TimelineModel model() {
    TimelineModel model = new TimelineModel();
    events().forEach(model::apply);
    return model;
  }
}
