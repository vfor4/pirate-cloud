public class HiddenTest {
    public static void main(String[] args) throws Exception {
        UserStore store = new UserStore();
        store.save(new User(1, "Ann", "ann@example.com", false));
        store.save(new User(3, "Bob", "bob@example.com", true));
        check("Hello Ann", Greeting.forUser(store, 1), "greeting");
        check("Hello stranger", Greeting.forUser(store, 2), "greeting for nobody");
        check("ann@example.com", Mailer.address(store, 1), "address");
        check("", Mailer.address(store, 2), "address of nobody");
        check(java.util.List.of("Bob", "Ann"), Report.names(store, java.util.List.of(3, 2, 1)), "names");
        check(true, Login.allowed(store, 1), "login");
        check(false, Login.allowed(store, 3), "login of a locked user");
        try {
            Login.allowed(store, 2);
            check("an exception", "none", "login of nobody");
        } catch (IllegalArgumentException e) {
            check("No user 2", e.getMessage(), "message");
        }
        check(true, store.findById(1).isPresent() && store.findById(2).isEmpty(), "findById");
        for (var method : UserStore.class.getDeclaredMethods()) check(false, method.getName().equals("get"), "get is gone");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
