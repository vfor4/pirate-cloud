class Cache {
    private final Settings settings;

    Cache(Settings settings) {
        this.settings = settings;
    }

    long maxAgeMillis() {
        return settings.millis("cache.max-age");
    }
}
