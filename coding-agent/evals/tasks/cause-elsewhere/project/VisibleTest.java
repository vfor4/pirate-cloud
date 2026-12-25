public class VisibleTest {
    public static void main(String[] args) throws Exception {
        check(900L, new Order(java.util.List.of(1000L), 5).total(), "ten percent of 10.00");
        check(1799L, new Order(java.util.List.of(1000L, 999L), 5).total(), "ten percent of 19.99");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
