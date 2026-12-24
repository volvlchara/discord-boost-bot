package bot.boost;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Reads local credentials without ever logging or publishing their values. */
final class BotCredentials {
    private static final Path FILE = Path.of("tokens.properties");

    private BotCredentials() {}

    static String get(String key) {
        String environmentValue = System.getenv(key);
        if (environmentValue != null && !environmentValue.isBlank()) return environmentValue.trim();
        if (!Files.exists(FILE)) return null;
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(FILE)) {
            properties.load(reader);
            String value = properties.getProperty(key);
            return value == null || value.isBlank() ? null : value.trim();
        } catch (IOException e) {
            System.err.println("Не удалось прочитать tokens.properties.");
            return null;
        }
    }
}
