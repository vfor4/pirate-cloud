public class HiddenTest {
    public static void main(String[] args) throws Exception {
        check("[B, C, D, A]", run(0, 0, 3), "to the end");
        check("[D, A, B, C]", run(0, 3, 0), "to the start");
        check("[A, C, B, D]", run(0, 1, 2), "one further");
        check("[A, B, C, D]", run(0, 2, 2), "same place");
        for (int start = 0; start < 4; start++) {
            for (int from = 0; from < 4; from++) {
                for (int to = 0; to < 4; to++) {
                    Playlist list = list(start);
                    String before = list.current();
                    list.move(from, to);
                    check(before, list.current(), "current song after move " + from + " to " + to);
                }
            }
        }
        for (int[] bad : new int[][] {{-1, 0}, {0, -1}, {4, 0}, {0, 4}}) {
            Playlist list = list(1);
            try {
                list.move(bad[0], bad[1]);
                check("an exception", "none", "bad index");
            } catch (IndexOutOfBoundsException e) {
                check("[A, B, C, D]", list.songs().toString(), "unchanged after a bad index");
                check("B", list.current(), "current after a bad index");
            }
        }
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }

    static Playlist list(int steps) {
        Playlist list = new Playlist();
        for (String song : "A B C D".split(" ")) list.add(song);
        for (int i = 0; i < steps; i++) list.next();
        return list;
    }

    static String run(int steps, int from, int to) {
        Playlist list = list(steps);
        list.move(from, to);
        return list.songs().toString();
    }
}
