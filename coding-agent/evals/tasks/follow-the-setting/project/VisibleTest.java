public class VisibleTest {
    public static void main(String[] args) throws Exception {
        Settings settings = new Settings(java.nio.file.Path.of("settings.properties"));
        check(3, new Retry(settings).attempts(), "attempts");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
