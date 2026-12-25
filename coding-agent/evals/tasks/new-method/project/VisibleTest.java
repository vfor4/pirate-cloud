public class VisibleTest {
    public static void main(String[] args) throws Exception {
        Playlist list = new Playlist();
        for (String song : "A B C D".split(" ")) list.add(song);
        list.next();
        check("B", list.current(), "current song");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
