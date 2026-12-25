class Cache {
    private final Settings settings;

    Cache(Settings settings) {
        this.settings = settings;
    }

    long maxAgeMillis() {
        return settings.number("cache.max-age");
    }
}
