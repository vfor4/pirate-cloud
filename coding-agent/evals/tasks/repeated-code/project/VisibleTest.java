public class VisibleTest {
    public static void main(String[] args) throws Exception {
        check(true, AddressForm.isCityValid("Rome"), "short name");
        check(false, AddressForm.isCityValid("x".repeat(61)), "too long");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
