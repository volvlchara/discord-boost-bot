package bot.boost;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Per-server settings saved to a JSON file so they survive restarts. */
public final class Storage {

    public static final class GuildSettings {
        public Integer goal;
        public Long liveChannelId;
        public Long liveMessageId;
        /** Roles taken away by /role, kept so /roles can give them back: user id -> role ids. */
        public Map<Long, java.util.List<Long>> savedRoles;
        /** Private admin messages and member replies, persisted so Telegram history survives restarts. */
        public Map<String, PrivateMessage> privateMessages;
    }

    public static final class PrivateMessage {
        public String id;
        public long guildId;
        public long recipientId;
        public long senderId;
        public String guildName;
        public String recipientName;
        public String senderName;
        public String subject;
        public String message;
        public String replySubject;
        public String reply;
        public long sentAt;
        public Long repliedAt;
        public boolean read;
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

    public synchronized PrivateMessage getPrivateMessage(long guildId, String id) {
        GuildSettings settings = data.get(guildId);
        return settings == null || settings.privateMessages == null
                ? null : settings.privateMessages.get(id);
    }

    public synchronized List<PrivateMessage> getPrivateMessageHistory(long guildId, long recipientId) {
        GuildSettings settings = data.get(guildId);
        if (settings == null || settings.privateMessages == null) return List.of();
        List<PrivateMessage> history = new ArrayList<>();
        for (PrivateMessage message : settings.privateMessages.values()) {
            if (message.recipientId == recipientId) history.add(message);
        }
        history.sort(Comparator.comparingLong(message -> message.sentAt));
        return history;
    }

    public synchronized void savePrivateMessage(PrivateMessage message) {
        GuildSettings settings = get(message.guildId);
        if (settings.privateMessages == null) settings.privateMessages = new HashMap<>();
        settings.privateMessages.put(message.id, message);
        save();
    }

    public synchronized boolean recordPrivateMessageReply(
            long guildId, String id, String subject, String reply, long repliedAt) {
        PrivateMessage message = getPrivateMessage(guildId, id);
        if (message == null || message.reply != null) return false;
        message.replySubject = subject;
        message.reply = reply;
        message.repliedAt = repliedAt;
        save();
        return true;
    }

    public synchronized boolean markPrivateMessageRead(long guildId, String id) {
        PrivateMessage message = getPrivateMessage(guildId, id);
        if (message == null) return false;
        message.read = true;
        save();
        return true;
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
