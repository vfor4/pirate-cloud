public class HiddenTest {
    public static void main(String[] args) throws Exception {
        String[] parts = {"pump", "valve", "motor", "sensor", "door", "fan", "heater"};
        String[] problems = {"too hot", "blocked", "not connected", "too slow", "worn out"};
        for (int i = 0; i < 1500; i++) {
            check(parts[i % 7] + " " + (i / 7 + 1) + " " + problems[i * 3 % 5], Codes.name(i), "code " + i);
        }
        check("unknown", Codes.name(1500), "unknown code");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
