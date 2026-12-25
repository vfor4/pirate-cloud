public class VisibleTest {
    public static void main(String[] args) throws Exception {
        check("abc", Text.shorten("abc", 5), "short text");
        check("Abc", Text.capitalize("abc"), "capitalize");
        check(2, Text.countWords("a b"), "two words");
        check(true, Text.isBlank(""), "blank");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
