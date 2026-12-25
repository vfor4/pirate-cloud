public class VisibleTest {
    public static void main(String[] args) throws Exception {
        check("pump 1 too hot", Codes.name(0), "first code");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
