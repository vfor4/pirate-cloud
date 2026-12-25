import java.util.List;

/** Prints rows as aligned text. */
class Table {
    static String line(List<String> cells, int width) {
        StringBuilder line = new StringBuilder();
        for (String cell : cells) line.append(cell).append(" ".repeat(Math.max(0, width - cell.length())));
        return line.toString().stripTrailing();
    }

    static String header(List<String> cells, int width) {
        String line = line(cells, width).toUpperCase();
        return line + "\n" + "-".repeat(line.length());
    }
}
