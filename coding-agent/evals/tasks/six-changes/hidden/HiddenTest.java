public class HiddenTest {
    public static void main(String[] args) throws Exception {
        check("abcde", Text.shorten("abcde", 5), "fits exactly");
        check("ab...", Text.shorten("abcdef", 5), "1 shorten");
        check("...", Text.shorten("abcdef", 3), "1 shorten to 3");
        check("", Text.capitalize(""), "2 capitalize nothing");
        check("Abc", Text.capitalize("abc"), "2 capitalize");
        check(2, Text.countWords("  a   b "), "3 count words");
        check(0, Text.countWords("   "), "3 no words");
        check(0, Text.countWords(""), "3 empty");
        check(true, Text.isBlank(null) && Text.isBlank(" \t\n") && Text.isBlank(""), "4 blank");
        check(false, Text.isBlank(" a "), "4 not blank");
        check("a   b", Table.line(java.util.List.of("a", "b"), 4), "5 no spaces at the end");
        check("A   BC\n------", Table.header(java.util.List.of("a", "bc"), 4), "6 header");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
