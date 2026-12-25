package agent.ui;

import java.util.List;

/** A simple diff: finds the first and the last line that differ and shows everything between them as changed. */
final class DiffText {

    private static final int CONTEXT = 3;

    private DiffText() {}

    /** @param before null if the file is new */
    static String of(String before, String after) {
        List<String> old = before == null ? List.of() : before.lines().toList();
        List<String> now = after.lines().toList();
        int start = 0;
        while (start < old.size() && start < now.size() && old.get(start).equals(now.get(start))) start++;
        int sameEnd = 0;
        while (sameEnd < Math.min(old.size(), now.size()) - start
                && old.get(old.size() - 1 - sameEnd).equals(now.get(now.size() - 1 - sameEnd))) {
            sameEnd++;
        }
        var text = new StringBuilder();
        for (int i = Math.max(0, start - CONTEXT); i < start; i++) line(text, i + 1, ' ', old.get(i));
        for (int i = start; i < old.size() - sameEnd; i++) line(text, i + 1, '-', old.get(i));
        for (int i = start; i < now.size() - sameEnd; i++) line(text, i + 1, '+', now.get(i));
        int end = old.size() - sameEnd;
        for (int i = end; i < Math.min(old.size(), end + CONTEXT); i++) {
            line(text, i + 1 + now.size() - old.size(), ' ', old.get(i));
        }
        return text.isEmpty() ? "(only line ends or nothing at all changes)\n" : text.toString();
    }

    private static void line(StringBuilder text, int number, char mark, String content) {
        text.append("%5d %c %s\n".formatted(number, mark, content));
    }
}
