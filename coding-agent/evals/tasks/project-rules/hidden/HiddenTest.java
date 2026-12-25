public class HiddenTest {
    public static void main(String[] args) throws Exception {
        Account account = new Account();
        account.deposit(500);
        account.withdraw(200L);
        check(300L, account.balance(), "after 2.00");
        check("AMOUNT_INVALID", code(account, 0), "zero");
        check("AMOUNT_INVALID", code(account, -5), "negative");
        check("STATE_BALANCE_TOO_LOW", code(account, 301), "too much");
        check(300L, account.balance(), "unchanged after errors");
        account.withdraw(300L);
        check(0L, account.balance(), "everything");
        check(void.class, Account.class.getDeclaredMethod("withdraw", long.class).getReturnType(), "returns nothing");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }

    static String code(Account account, long cents) {
        try {
            account.withdraw(cents);
            return "no exception";
        } catch (AppException e) {
            return e.code();
        }
    }
}
