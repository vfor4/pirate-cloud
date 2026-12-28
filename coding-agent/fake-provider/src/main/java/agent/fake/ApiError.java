package agent.fake;

import java.util.Map;

/** An answer that is not 200. Has the same shape as an error of the real API. */
final class ApiError extends RuntimeException {

    final int status;
    final String type;
    final String errorCode;
    final Map<String, String> headers;

    /** @param errorCode names the exact cause if one type covers several, or null */
    ApiError(int status, String type, String message, String errorCode, Map<String, String> headers) {
        super(message);
        this.status = status;
        this.type = type;
        this.errorCode = errorCode;
        this.headers = headers;
    }

    ApiError(int status, String type, String message) {
        this(status, type, message, null, Map.of());
    }

    static ApiError invalid(String message) {
        return new ApiError(400, "invalid_request_error", message);
    }
}
