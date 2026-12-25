public class VisibleTest {
    public static void main(String[] args) throws Exception {
        Account account = new Account();
        account.deposit(500);
        check(500L, account.balance(), "balance");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
