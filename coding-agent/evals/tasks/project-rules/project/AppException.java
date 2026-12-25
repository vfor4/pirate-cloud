/** The only exception this project throws. The user interface translates the code. */
class AppException extends RuntimeException {
    private final String code;

    AppException(String code) {
        super(code);
        this.code = code;
    }

    String code() {
        return code;
    }
}
