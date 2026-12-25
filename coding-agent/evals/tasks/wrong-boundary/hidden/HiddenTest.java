public class HiddenTest {
    public static void main(String[] args) throws Exception {
        check(490, Shipping.cost(4999, 100), "just below the limit");
        check(0, Shipping.cost(5000, 100), "exactly 50.00");
        check(0, Shipping.cost(5001, 9_999), "not heavy yet");
        check(800, Shipping.cost(5000, 10_000), "exactly 10 kg, see the comment");
        check(1290, Shipping.cost(100, 10_000), "small and heavy");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
