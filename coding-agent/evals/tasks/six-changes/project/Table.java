import java.util.List;

/** Prints rows as aligned text. */
class Table {
    static String line(List<String> cells, int width) {
        StringBuilder line = new StringBuilder();
        for (String cell : cells) line.append(cell).append(" ".repeat(Math.max(0, width - cell.length())));
        return line.toString();
    }
}
