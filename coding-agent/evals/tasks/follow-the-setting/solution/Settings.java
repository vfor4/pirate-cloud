import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

class Settings {
    private final Properties values = new Properties();

    Settings(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            values.load(in);
        }
    }

    String text(String key) {
        return values.getProperty(key);
    }

    int number(String key) {
        return Integer.parseInt(values.getProperty(key).replaceAll("[^0-9]", ""));
    }

    long millis(String key) {
        String value = values.getProperty(key).strip();
        if (value.endsWith("ms")) return Long.parseLong(value.substring(0, value.length() - 2).strip());
        if (value.endsWith("s")) return 1000 * Long.parseLong(value.substring(0, value.length() - 1).strip());
        if (value.endsWith("m")) return 60_000 * Long.parseLong(value.substring(0, value.length() - 1).strip());
        return Long.parseLong(value);
    }
}
