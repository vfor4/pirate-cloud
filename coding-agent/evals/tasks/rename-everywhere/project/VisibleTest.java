public class VisibleTest {
    public static void main(String[] args) throws Exception {
        UserStore store = new UserStore();
        store.save(new User(1, "Ann", "ann@example.com", false));
        check("Hello Ann", Greeting.forUser(store, 1), "greeting");
        check("Hello stranger", Greeting.forUser(store, 2), "greeting for nobody");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
