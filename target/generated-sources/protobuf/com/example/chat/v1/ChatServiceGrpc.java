package com.example.chat.v1;

import static io.grpc.MethodDescriptor.generateFullMethodName;

/**
 * <pre>
 * Sends commands to a conversation and streams what happens in it.
 * </pre>
 */
@io.grpc.stub.annotations.GrpcGenerated
public final class ChatServiceGrpc {

  private ChatServiceGrpc() {}

  public static final java.lang.String SERVICE_NAME = "chat.v1.ChatService";

  // Static method descriptors that strictly reflect the proto.
  private static volatile io.grpc.MethodDescriptor<com.example.chat.v1.PerformActionRequest,
      com.example.chat.v1.PerformActionResponse> getPerformActionMethod;

  @io.grpc.stub.annotations.RpcMethod(
      fullMethodName = SERVICE_NAME + '/' + "PerformAction",
      requestType = com.example.chat.v1.PerformActionRequest.class,
      responseType = com.example.chat.v1.PerformActionResponse.class,
      methodType = io.grpc.MethodDescriptor.MethodType.UNARY)
  public static io.grpc.MethodDescriptor<com.example.chat.v1.PerformActionRequest,
      com.example.chat.v1.PerformActionResponse> getPerformActionMethod() {
    io.grpc.MethodDescriptor<com.example.chat.v1.PerformActionRequest, com.example.chat.v1.PerformActionResponse> getPerformActionMethod;
    if ((getPerformActionMethod = ChatServiceGrpc.getPerformActionMethod) == null) {
      synchronized (ChatServiceGrpc.class) {
        if ((getPerformActionMethod = ChatServiceGrpc.getPerformActionMethod) == null) {
          ChatServiceGrpc.getPerformActionMethod = getPerformActionMethod =
              io.grpc.MethodDescriptor.<com.example.chat.v1.PerformActionRequest, com.example.chat.v1.PerformActionResponse>newBuilder()
              .setType(io.grpc.MethodDescriptor.MethodType.UNARY)
              .setFullMethodName(generateFullMethodName(SERVICE_NAME, "PerformAction"))
              .setIdempotent(true)
              .setSampledToLocalTracing(true)
              .setRequestMarshaller(io.grpc.protobuf.ProtoUtils.marshaller(
                  com.example.chat.v1.PerformActionRequest.getDefaultInstance()))
              .setResponseMarshaller(io.grpc.protobuf.ProtoUtils.marshaller(
                  com.example.chat.v1.PerformActionResponse.getDefaultInstance()))
              .setSchemaDescriptor(new ChatServiceMethodDescriptorSupplier("PerformAction"))
              .build();
        }
      }
    }
    return getPerformActionMethod;
  }

  private static volatile io.grpc.MethodDescriptor<com.example.chat.v1.StreamTimelineRequest,
      com.example.chat.v1.StreamTimelineResponse> getStreamTimelineMethod;

  @io.grpc.stub.annotations.RpcMethod(
      fullMethodName = SERVICE_NAME + '/' + "StreamTimeline",
      requestType = com.example.chat.v1.StreamTimelineRequest.class,
      responseType = com.example.chat.v1.StreamTimelineResponse.class,
      methodType = io.grpc.MethodDescriptor.MethodType.SERVER_STREAMING)
  public static io.grpc.MethodDescriptor<com.example.chat.v1.StreamTimelineRequest,
      com.example.chat.v1.StreamTimelineResponse> getStreamTimelineMethod() {
    io.grpc.MethodDescriptor<com.example.chat.v1.StreamTimelineRequest, com.example.chat.v1.StreamTimelineResponse> getStreamTimelineMethod;
    if ((getStreamTimelineMethod = ChatServiceGrpc.getStreamTimelineMethod) == null) {
      synchronized (ChatServiceGrpc.class) {
        if ((getStreamTimelineMethod = ChatServiceGrpc.getStreamTimelineMethod) == null) {
          ChatServiceGrpc.getStreamTimelineMethod = getStreamTimelineMethod =
              io.grpc.MethodDescriptor.<com.example.chat.v1.StreamTimelineRequest, com.example.chat.v1.StreamTimelineResponse>newBuilder()
              .setType(io.grpc.MethodDescriptor.MethodType.SERVER_STREAMING)
              .setFullMethodName(generateFullMethodName(SERVICE_NAME, "StreamTimeline"))
              .setSampledToLocalTracing(true)
              .setRequestMarshaller(io.grpc.protobuf.ProtoUtils.marshaller(
                  com.example.chat.v1.StreamTimelineRequest.getDefaultInstance()))
              .setResponseMarshaller(io.grpc.protobuf.ProtoUtils.marshaller(
                  com.example.chat.v1.StreamTimelineResponse.getDefaultInstance()))
              .setSchemaDescriptor(new ChatServiceMethodDescriptorSupplier("StreamTimeline"))
              .build();
        }
      }
    }
    return getStreamTimelineMethod;
  }

  /**
   * Creates a new async stub that supports all call types for the service
   */
  public static ChatServiceStub newStub(io.grpc.Channel channel) {
    io.grpc.stub.AbstractStub.StubFactory<ChatServiceStub> factory =
      new io.grpc.stub.AbstractStub.StubFactory<ChatServiceStub>() {
        @java.lang.Override
        public ChatServiceStub newStub(io.grpc.Channel channel, io.grpc.CallOptions callOptions) {
          return new ChatServiceStub(channel, callOptions);
        }
      };
    return ChatServiceStub.newStub(factory, channel);
  }

  /**
   * Creates a new blocking-style stub that supports all types of calls on the service
   */
  public static ChatServiceBlockingV2Stub newBlockingV2Stub(
      io.grpc.Channel channel) {
    io.grpc.stub.AbstractStub.StubFactory<ChatServiceBlockingV2Stub> factory =
      new io.grpc.stub.AbstractStub.StubFactory<ChatServiceBlockingV2Stub>() {
        @java.lang.Override
        public ChatServiceBlockingV2Stub newStub(io.grpc.Channel channel, io.grpc.CallOptions callOptions) {
          return new ChatServiceBlockingV2Stub(channel, callOptions);
        }
      };
    return ChatServiceBlockingV2Stub.newStub(factory, channel);
  }

  /**
   * Creates a new blocking-style stub that supports unary and streaming output calls on the service
   */
  public static ChatServiceBlockingStub newBlockingStub(
      io.grpc.Channel channel) {
    io.grpc.stub.AbstractStub.StubFactory<ChatServiceBlockingStub> factory =
      new io.grpc.stub.AbstractStub.StubFactory<ChatServiceBlockingStub>() {
        @java.lang.Override
        public ChatServiceBlockingStub newStub(io.grpc.Channel channel, io.grpc.CallOptions callOptions) {
          return new ChatServiceBlockingStub(channel, callOptions);
        }
      };
    return ChatServiceBlockingStub.newStub(factory, channel);
  }

  /**
   * Creates a new ListenableFuture-style stub that supports unary calls on the service
   */
  public static ChatServiceFutureStub newFutureStub(
      io.grpc.Channel channel) {
    io.grpc.stub.AbstractStub.StubFactory<ChatServiceFutureStub> factory =
      new io.grpc.stub.AbstractStub.StubFactory<ChatServiceFutureStub>() {
        @java.lang.Override
        public ChatServiceFutureStub newStub(io.grpc.Channel channel, io.grpc.CallOptions callOptions) {
          return new ChatServiceFutureStub(channel, callOptions);
        }
      };
    return ChatServiceFutureStub.newStub(factory, channel);
  }

  /**
   * <pre>
   * Sends commands to a conversation and streams what happens in it.
   * </pre>
   */
  public interface AsyncService {

    /**
     * <pre>
     * Sends one command to a conversation.
     * Returns as soon as the command is accepted. It does not wait for the
     * reply, which arrives through StreamTimeline.
     * Safe to retry: repeating a request with the same action_id has no further
     * effect and returns the original response.
     * Errors:
     *   INVALID_ARGUMENT     a required field is missing or invalid
     *   NOT_FOUND            the conversation or message does not exist
     *   ALREADY_EXISTS       action_id was already used for a different command
     *   FAILED_PRECONDITION  not possible now, such as stopping a finished reply
     * </pre>
     */
    default void performAction(com.example.chat.v1.PerformActionRequest request,
        io.grpc.stub.StreamObserver<com.example.chat.v1.PerformActionResponse> responseObserver) {
      io.grpc.stub.ServerCalls.asyncUnimplementedUnaryCall(getPerformActionMethod(), responseObserver);
    }

    /**
     * <pre>
     * Watches one conversation and streams every change to it.
     * The stream stays open until the client cancels it. After a disconnect,
     * call again with the last cursor received to continue without losing or
     * repeating events.
     * Errors:
     *   INVALID_ARGUMENT  the cursor is malformed
     *   NOT_FOUND         the conversation does not exist
     *   OUT_OF_RANGE      the cursor is too old; reconnect with an empty cursor
     * </pre>
     */
    default void streamTimeline(com.example.chat.v1.StreamTimelineRequest request,
        io.grpc.stub.StreamObserver<com.example.chat.v1.StreamTimelineResponse> responseObserver) {
      io.grpc.stub.ServerCalls.asyncUnimplementedUnaryCall(getStreamTimelineMethod(), responseObserver);
    }
  }

  /**
   * Base class for the server implementation of the service ChatService.
   * <pre>
   * Sends commands to a conversation and streams what happens in it.
   * </pre>
   */
  public static abstract class ChatServiceImplBase
      implements io.grpc.BindableService, AsyncService {

    @java.lang.Override public final io.grpc.ServerServiceDefinition bindService() {
      return ChatServiceGrpc.bindService(this);
    }
  }

  /**
   * A stub to allow clients to do asynchronous rpc calls to service ChatService.
   * <pre>
   * Sends commands to a conversation and streams what happens in it.
   * </pre>
   */
  public static final class ChatServiceStub
      extends io.grpc.stub.AbstractAsyncStub<ChatServiceStub> {
    private ChatServiceStub(
        io.grpc.Channel channel, io.grpc.CallOptions callOptions) {
      super(channel, callOptions);
    }

    @java.lang.Override
    protected ChatServiceStub build(
        io.grpc.Channel channel, io.grpc.CallOptions callOptions) {
      return new ChatServiceStub(channel, callOptions);
    }

    /**
     * <pre>
     * Sends one command to a conversation.
     * Returns as soon as the command is accepted. It does not wait for the
     * reply, which arrives through StreamTimeline.
     * Safe to retry: repeating a request with the same action_id has no further
     * effect and returns the original response.
     * Errors:
     *   INVALID_ARGUMENT     a required field is missing or invalid
     *   NOT_FOUND            the conversation or message does not exist
     *   ALREADY_EXISTS       action_id was already used for a different command
     *   FAILED_PRECONDITION  not possible now, such as stopping a finished reply
     * </pre>
     */
    public void performAction(com.example.chat.v1.PerformActionRequest request,
        io.grpc.stub.StreamObserver<com.example.chat.v1.PerformActionResponse> responseObserver) {
      io.grpc.stub.ClientCalls.asyncUnaryCall(
          getChannel().newCall(getPerformActionMethod(), getCallOptions()), request, responseObserver);
    }

    /**
     * <pre>
     * Watches one conversation and streams every change to it.
     * The stream stays open until the client cancels it. After a disconnect,
     * call again with the last cursor received to continue without losing or
     * repeating events.
     * Errors:
     *   INVALID_ARGUMENT  the cursor is malformed
     *   NOT_FOUND         the conversation does not exist
     *   OUT_OF_RANGE      the cursor is too old; reconnect with an empty cursor
     * </pre>
     */
    public void streamTimeline(com.example.chat.v1.StreamTimelineRequest request,
        io.grpc.stub.StreamObserver<com.example.chat.v1.StreamTimelineResponse> responseObserver) {
      io.grpc.stub.ClientCalls.asyncServerStreamingCall(
          getChannel().newCall(getStreamTimelineMethod(), getCallOptions()), request, responseObserver);
    }
  }

  /**
   * A stub to allow clients to do synchronous rpc calls to service ChatService.
   * <pre>
   * Sends commands to a conversation and streams what happens in it.
   * </pre>
   */
  public static final class ChatServiceBlockingV2Stub
      extends io.grpc.stub.AbstractBlockingStub<ChatServiceBlockingV2Stub> {
    private ChatServiceBlockingV2Stub(
        io.grpc.Channel channel, io.grpc.CallOptions callOptions) {
      super(channel, callOptions);
    }

    @java.lang.Override
    protected ChatServiceBlockingV2Stub build(
        io.grpc.Channel channel, io.grpc.CallOptions callOptions) {
      return new ChatServiceBlockingV2Stub(channel, callOptions);
    }

    /**
     * <pre>
     * Sends one command to a conversation.
     * Returns as soon as the command is accepted. It does not wait for the
     * reply, which arrives through StreamTimeline.
     * Safe to retry: repeating a request with the same action_id has no further
     * effect and returns the original response.
     * Errors:
     *   INVALID_ARGUMENT     a required field is missing or invalid
     *   NOT_FOUND            the conversation or message does not exist
     *   ALREADY_EXISTS       action_id was already used for a different command
     *   FAILED_PRECONDITION  not possible now, such as stopping a finished reply
     * </pre>
     */
    public com.example.chat.v1.PerformActionResponse performAction(com.example.chat.v1.PerformActionRequest request) throws io.grpc.StatusException {
      return io.grpc.stub.ClientCalls.blockingV2UnaryCall(
          getChannel(), getPerformActionMethod(), getCallOptions(), request);
    }

    /**
     * <pre>
     * Watches one conversation and streams every change to it.
     * The stream stays open until the client cancels it. After a disconnect,
     * call again with the last cursor received to continue without losing or
     * repeating events.
     * Errors:
     *   INVALID_ARGUMENT  the cursor is malformed
     *   NOT_FOUND         the conversation does not exist
     *   OUT_OF_RANGE      the cursor is too old; reconnect with an empty cursor
     * </pre>
     */
    @io.grpc.ExperimentalApi("https://github.com/grpc/grpc-java/issues/10918")
    public io.grpc.stub.BlockingClientCall<?, com.example.chat.v1.StreamTimelineResponse>
        streamTimeline(com.example.chat.v1.StreamTimelineRequest request) {
      return io.grpc.stub.ClientCalls.blockingV2ServerStreamingCall(
          getChannel(), getStreamTimelineMethod(), getCallOptions(), request);
    }
  }

  /**
   * A stub to allow clients to do limited synchronous rpc calls to service ChatService.
   * <pre>
   * Sends commands to a conversation and streams what happens in it.
   * </pre>
   */
  public static final class ChatServiceBlockingStub
      extends io.grpc.stub.AbstractBlockingStub<ChatServiceBlockingStub> {
    private ChatServiceBlockingStub(
        io.grpc.Channel channel, io.grpc.CallOptions callOptions) {
      super(channel, callOptions);
    }

    @java.lang.Override
    protected ChatServiceBlockingStub build(
        io.grpc.Channel channel, io.grpc.CallOptions callOptions) {
      return new ChatServiceBlockingStub(channel, callOptions);
    }

    /**
     * <pre>
     * Sends one command to a conversation.
     * Returns as soon as the command is accepted. It does not wait for the
     * reply, which arrives through StreamTimeline.
     * Safe to retry: repeating a request with the same action_id has no further
     * effect and returns the original response.
     * Errors:
     *   INVALID_ARGUMENT     a required field is missing or invalid
     *   NOT_FOUND            the conversation or message does not exist
     *   ALREADY_EXISTS       action_id was already used for a different command
     *   FAILED_PRECONDITION  not possible now, such as stopping a finished reply
     * </pre>
     */
    public com.example.chat.v1.PerformActionResponse performAction(com.example.chat.v1.PerformActionRequest request) {
      return io.grpc.stub.ClientCalls.blockingUnaryCall(
          getChannel(), getPerformActionMethod(), getCallOptions(), request);
    }

    /**
     * <pre>
     * Watches one conversation and streams every change to it.
     * The stream stays open until the client cancels it. After a disconnect,
     * call again with the last cursor received to continue without losing or
     * repeating events.
     * Errors:
     *   INVALID_ARGUMENT  the cursor is malformed
     *   NOT_FOUND         the conversation does not exist
     *   OUT_OF_RANGE      the cursor is too old; reconnect with an empty cursor
     * </pre>
     */
    public java.util.Iterator<com.example.chat.v1.StreamTimelineResponse> streamTimeline(
        com.example.chat.v1.StreamTimelineRequest request) {
      return io.grpc.stub.ClientCalls.blockingServerStreamingCall(
          getChannel(), getStreamTimelineMethod(), getCallOptions(), request);
    }
  }

  /**
   * A stub to allow clients to do ListenableFuture-style rpc calls to service ChatService.
   * <pre>
   * Sends commands to a conversation and streams what happens in it.
   * </pre>
   */
  public static final class ChatServiceFutureStub
      extends io.grpc.stub.AbstractFutureStub<ChatServiceFutureStub> {
    private ChatServiceFutureStub(
        io.grpc.Channel channel, io.grpc.CallOptions callOptions) {
      super(channel, callOptions);
    }

    @java.lang.Override
    protected ChatServiceFutureStub build(
        io.grpc.Channel channel, io.grpc.CallOptions callOptions) {
      return new ChatServiceFutureStub(channel, callOptions);
    }

    /**
     * <pre>
     * Sends one command to a conversation.
     * Returns as soon as the command is accepted. It does not wait for the
     * reply, which arrives through StreamTimeline.
     * Safe to retry: repeating a request with the same action_id has no further
     * effect and returns the original response.
     * Errors:
     *   INVALID_ARGUMENT     a required field is missing or invalid
     *   NOT_FOUND            the conversation or message does not exist
     *   ALREADY_EXISTS       action_id was already used for a different command
     *   FAILED_PRECONDITION  not possible now, such as stopping a finished reply
     * </pre>
     */
    public com.google.common.util.concurrent.ListenableFuture<com.example.chat.v1.PerformActionResponse> performAction(
        com.example.chat.v1.PerformActionRequest request) {
      return io.grpc.stub.ClientCalls.futureUnaryCall(
          getChannel().newCall(getPerformActionMethod(), getCallOptions()), request);
    }
  }

  private static final int METHODID_PERFORM_ACTION = 0;
  private static final int METHODID_STREAM_TIMELINE = 1;

  private static final class MethodHandlers<Req, Resp> implements
      io.grpc.stub.ServerCalls.UnaryMethod<Req, Resp>,
      io.grpc.stub.ServerCalls.ServerStreamingMethod<Req, Resp>,
      io.grpc.stub.ServerCalls.ClientStreamingMethod<Req, Resp>,
      io.grpc.stub.ServerCalls.BidiStreamingMethod<Req, Resp> {
    private final AsyncService serviceImpl;
    private final int methodId;

    MethodHandlers(AsyncService serviceImpl, int methodId) {
      this.serviceImpl = serviceImpl;
      this.methodId = methodId;
    }

    @java.lang.Override
    @java.lang.SuppressWarnings("unchecked")
    public void invoke(Req request, io.grpc.stub.StreamObserver<Resp> responseObserver) {
      switch (methodId) {
        case METHODID_PERFORM_ACTION:
          serviceImpl.performAction((com.example.chat.v1.PerformActionRequest) request,
              (io.grpc.stub.StreamObserver<com.example.chat.v1.PerformActionResponse>) responseObserver);
          break;
        case METHODID_STREAM_TIMELINE:
          serviceImpl.streamTimeline((com.example.chat.v1.StreamTimelineRequest) request,
              (io.grpc.stub.StreamObserver<com.example.chat.v1.StreamTimelineResponse>) responseObserver);
          break;
        default:
          throw new AssertionError();
      }
    }

    @java.lang.Override
    @java.lang.SuppressWarnings("unchecked")
    public io.grpc.stub.StreamObserver<Req> invoke(
        io.grpc.stub.StreamObserver<Resp> responseObserver) {
      switch (methodId) {
        default:
          throw new AssertionError();
      }
    }
  }

  public static final io.grpc.ServerServiceDefinition bindService(AsyncService service) {
    return io.grpc.ServerServiceDefinition.builder(getServiceDescriptor())
        .addMethod(
          getPerformActionMethod(),
          io.grpc.stub.ServerCalls.asyncUnaryCall(
            new MethodHandlers<
              com.example.chat.v1.PerformActionRequest,
              com.example.chat.v1.PerformActionResponse>(
                service, METHODID_PERFORM_ACTION)))
        .addMethod(
          getStreamTimelineMethod(),
          io.grpc.stub.ServerCalls.asyncServerStreamingCall(
            new MethodHandlers<
              com.example.chat.v1.StreamTimelineRequest,
              com.example.chat.v1.StreamTimelineResponse>(
                service, METHODID_STREAM_TIMELINE)))
        .build();
  }

  private static abstract class ChatServiceBaseDescriptorSupplier
      implements io.grpc.protobuf.ProtoFileDescriptorSupplier, io.grpc.protobuf.ProtoServiceDescriptorSupplier {
    ChatServiceBaseDescriptorSupplier() {}

    @java.lang.Override
    public com.google.protobuf.Descriptors.FileDescriptor getFileDescriptor() {
      return com.example.chat.v1.ChatServiceProto.getDescriptor();
    }

    @java.lang.Override
    public com.google.protobuf.Descriptors.ServiceDescriptor getServiceDescriptor() {
      return getFileDescriptor().findServiceByName("ChatService");
    }
  }

  private static final class ChatServiceFileDescriptorSupplier
      extends ChatServiceBaseDescriptorSupplier {
    ChatServiceFileDescriptorSupplier() {}
  }

  private static final class ChatServiceMethodDescriptorSupplier
      extends ChatServiceBaseDescriptorSupplier
      implements io.grpc.protobuf.ProtoMethodDescriptorSupplier {
    private final java.lang.String methodName;

    ChatServiceMethodDescriptorSupplier(java.lang.String methodName) {
      this.methodName = methodName;
    }

    @java.lang.Override
    public com.google.protobuf.Descriptors.MethodDescriptor getMethodDescriptor() {
      return getServiceDescriptor().findMethodByName(methodName);
    }
  }

  private static volatile io.grpc.ServiceDescriptor serviceDescriptor;

  public static io.grpc.ServiceDescriptor getServiceDescriptor() {
    io.grpc.ServiceDescriptor result = serviceDescriptor;
    if (result == null) {
      synchronized (ChatServiceGrpc.class) {
        result = serviceDescriptor;
        if (result == null) {
          serviceDescriptor = result = io.grpc.ServiceDescriptor.newBuilder(SERVICE_NAME)
              .setSchemaDescriptor(new ChatServiceFileDescriptorSupplier())
              .addMethod(getPerformActionMethod())
              .addMethod(getStreamTimelineMethod())
              .build();
        }
      }
    }
    return result;
  }
}
