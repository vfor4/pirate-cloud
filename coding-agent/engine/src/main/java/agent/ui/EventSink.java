package agent.ui;

/** Must be thread-safe: tools that run in parallel report from their own threads. */
public interface EventSink {
    void emit(AgentEvent event);
}
