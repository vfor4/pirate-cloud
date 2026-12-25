package agent.llm;

/** The connection went silent or ended before the answer was complete. */
class StreamBrokenException extends RuntimeException {
    private final boolean worthRetrying;

    StreamBrokenException(String message, boolean worthRetrying) {
        super(message);
        this.worthRetrying = worthRetrying;
    }

    boolean isWorthRetrying() {
        return worthRetrying;
    }
}
