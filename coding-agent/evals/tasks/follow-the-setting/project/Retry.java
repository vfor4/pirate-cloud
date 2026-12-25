/** Waits between two attempts. Everything it needs is in settings.properties. */
class Retry {
    private final Settings settings;

    Retry(Settings settings) {
        this.settings = settings;
    }

    int attempts() {
        return settings.number("retry.attempts");
    }

    long delayMillis() {
        return settings.number("retry.delay");
    }
}
