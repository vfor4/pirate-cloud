package agent.trace;

/** Writes down what the harness did. Must be thread-safe and must never throw: a full disk may not stop the agent. */
public interface Tracer {
    void record(TraceEntry entry);

    Tracer NONE = entry -> {};
}
