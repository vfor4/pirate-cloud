public class HiddenTest {
    public static void main(String[] args) throws Exception {
        java.nio.file.Path file = java.nio.file.Files.createTempFile("settings", ".properties");
        Object[][] cases = {{"2s", 2000L}, {"5m", 300_000L}, {"250ms", 250L}, {"40", 40L}, {"0s", 0L}};
        for (Object[] one : cases) {
            java.nio.file.Files.writeString(file, "retry.attempts=4\nretry.delay=" + one[0] + "\ncache.max-age=" + one[0] + "\n");
            Settings settings = new Settings(file);
            check(4, new Retry(settings).attempts(), "attempts");
            check(one[1], new Retry(settings).delayMillis(), "delay " + one[0]);
            check(one[1], new Cache(settings).maxAgeMillis(), "age " + one[0]);
        }
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
