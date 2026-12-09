package bot.boost;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Per-server settings saved to a JSON file so they survive restarts. */
public final class Storage {

    public static final class GuildSettings {
        public Integer goal;
        public Long liveChannelId;
        public Long liveMessageId;
    }

    private final Path file;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final Map<Long, GuildSettings> data;

    public Storage(Path file) {
        this.file = file;
        this.data = load();
    }

    private Map<Long, GuildSettings> load() {
        if (!Files.exists(file)) return new HashMap<>();
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            Map<Long, GuildSettings> map = gson.fromJson(json, new TypeToken<Map<Long, GuildSettings>>() {}.getType());
            return map != null ? map : new HashMap<>();
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось прочитать " + file, e);
        }
    }

    public synchronized GuildSettings get(long guildId) {
        return data.computeIfAbsent(guildId, id -> new GuildSettings());
    }

    public synchronized Map<Long, GuildSettings> all() {
        return new HashMap<>(data);
    }

    public synchronized void save() {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, gson.toJson(data), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось сохранить " + file, e);
        }
    }
}
