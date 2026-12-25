package agent.background;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Locale;

/** Writes down the cost of every model call of all background tasks: one line with day, task and dollars. */
final class Ledger {

    private final Path file;
    private final Clock clock;

    Ledger(Path file, Clock clock) {
        this.file = file;
        this.clock = clock;
    }

    /** @throws IllegalStateException if it cannot be saved. Without this file, no limit would hold after a restart. */
    synchronized void add(String task, double usd) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, String.format(Locale.ROOT, "%s %s %.8f%n", LocalDate.now(clock), task, usd),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot write down the cost in " + file + ": " + e.getMessage(), e);
        }
    }

    double today() throws IOException {
        return sum(0, LocalDate.now(clock).toString());
    }

    double ofTask(String task) throws IOException {
        return sum(1, task);
    }

    private synchronized double sum(int column, String value) throws IOException {
        if (!Files.exists(file)) return 0;
        double sum = 0;
        for (String line : Files.readAllLines(file)) {
            String[] parts = line.strip().split(" ");
            if (parts.length == 3 && parts[column].equals(value)) sum += Double.parseDouble(parts[2]);
        }
        return sum;
    }
}
