package bot.boost;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.audit.ActionType;
import net.dv8tion.jda.api.audit.AuditLogEntry;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.UserSnowflake;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.Duration;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Sends Discord moderation/message event cards to one paired Telegram private chat. */
public final class TelegramLogger implements AutoCloseable {
    private static final Gson GSON = new Gson();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DateTimeFormatter MOSCOW_TIME =
            DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.of("Europe/Moscow"));

    private final Path chatFile;
    private final Storage storage;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final ExecutorService sender = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "telegram-log-sender");
        t.setDaemon(true);
        return t;
    });

    private volatile String token;
    private volatile String chatId;
    private volatile String pendingCode;
    private volatile long pendingCodeExpiresAt;
    private volatile long updateOffset;
    private volatile JDA jda;
    private volatile boolean closed;
    private Thread pollThread;

    public TelegramLogger(Path chatFile, Storage storage) {
        this.chatFile = chatFile;
        this.storage = storage;
        try {
            if (Files.exists(chatFile)) chatId = Files.readString(chatFile, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            System.err.println("Не удалось прочитать настройки Telegram.");
        }
    }

    /** Start polling only for the one-time /start pairing flow; normal logging is send-only. */
    public synchronized void start(JDA api) {
        jda = api;
        token = BotCredentials.get("TELEGRAM_BOT_TOKEN");
        if (token == null || token.isBlank()) {
            token = null;
            System.out.println("Telegram-логи отключены: не задан TELEGRAM_BOT_TOKEN.");
            return;
        }
        if (isPaired()) startPolling();
    }

    /** Create a short-lived code to pair the Telegram bot with the user's private chat. */
    public synchronized String newPairingCode() {
        if (token == null) return null;
        pendingCode = String.format("%06d", RANDOM.nextInt(1_000_000));
        pendingCodeExpiresAt = System.currentTimeMillis() + Duration.ofMinutes(10).toMillis();
        startPolling();
        return pendingCode;
    }

    private synchronized void startPolling() {
        if (pollThread == null || !pollThread.isAlive()) {
            pollThread = new Thread(this::pollUpdates, "telegram-pairing-poller");
            pollThread.setDaemon(true);
            pollThread.start();
        }
    }

    public boolean isConfigured() {
        return token != null;
    }

    public boolean isPaired() {
        return chatId != null && !chatId.isBlank();
    }

    public void sendCard(String title, String body, String[][] buttons) {
        String destination = chatId;
        if (destination == null || token == null) return;
        sender.execute(() -> {
            try {
                JsonObject params = new JsonObject();
                params.addProperty("chat_id", destination);
                params.addProperty("text", "<b>" + escape(title) + "</b>\n" + body);
                params.addProperty("parse_mode", "HTML");
                params.addProperty("disable_web_page_preview", true);
                if (buttons != null && buttons.length > 0) {
                    JsonArray rows = new JsonArray();
                    for (String[] row : buttons) {
                        JsonArray items = new JsonArray();
                        for (int i = 0; i + 1 < row.length; i += 2) {
                            JsonObject button = new JsonObject();
                            button.addProperty("text", row[i]);
                            String value = row[i + 1];
                            if (value.startsWith("https://")) button.addProperty("url", value);
                            else button.addProperty("callback_data", value);
                            items.add(button);
                        }
                        rows.add(items);
                    }
                    JsonObject markup = new JsonObject();
                    markup.add("inline_keyboard", rows);
                    params.add("reply_markup", markup);
                }
                api("sendMessage", params);
            } catch (Exception e) {
                System.err.println("Не удалось отправить событие в Telegram: " + e.getMessage());
            }
        });
    }

    private void pollUpdates() {
        while (!closed && token != null) {
            try {
                JsonObject params = new JsonObject();
                params.addProperty("timeout", 25);
                params.addProperty("offset", updateOffset);
                JsonObject response = api("getUpdates", params);
                JsonArray updates = response.getAsJsonArray("result");
                if (updates == null) continue;
                for (JsonElement item : updates) {
                    JsonObject update = item.getAsJsonObject();
                    updateOffset = update.get("update_id").getAsLong() + 1;
                    if (update.has("message")) handlePairMessage(update.getAsJsonObject("message"));
                    if (update.has("callback_query")) handleCallback(update.getAsJsonObject("callback_query"));
                }
            } catch (Exception e) {
                if (!closed) {
                    System.err.println("Telegram pairing poll failed: " + e.getMessage());
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }
    }

    private void handlePairMessage(JsonObject message) {
        if (!message.has("chat") || !message.has("text")) return;
        JsonObject chat = message.getAsJsonObject("chat");
        if (!"private".equals(chat.get("type").getAsString())) return;
        String text = message.get("text").getAsString().trim();
        String[] parts = text.split("\\s+", 2);
        if (parts.length != 2 || !(parts[0].equals("/start") || parts[0].equals("/link"))) return;

        String code = parts[1].split("@", 2)[0].trim();
        synchronized (this) {
            if (pendingCode == null || System.currentTimeMillis() > pendingCodeExpiresAt
                    || !pendingCode.equals(code)) {
                return;
            }
            chatId = chat.get("id").getAsString();
            pendingCode = null;
            try {
                Files.createDirectories(chatFile.getParent());
                Files.writeString(chatFile, chatId, StandardCharsets.UTF_8);
            } catch (IOException e) {
                chatId = null;
                System.err.println("Не удалось сохранить подключение Telegram.");
                return;
            }
        }
        JsonObject answer = new JsonObject();
        answer.addProperty("chat_id", chatId);
        answer.addProperty("text", "Готово! Этот чат подключён для личных уведомлений Discord.");
        try {
            api("sendMessage", answer);
        } catch (Exception e) {
            System.err.println("Telegram pair confirmation failed: " + e.getMessage());
        }
    }

    private void handleCallback(JsonObject query) {
        if (!query.has("message") || !query.has("data")) return;
        JsonObject message = query.getAsJsonObject("message");
        String receivedChat = message.getAsJsonObject("chat").get("id").getAsString();
        if (chatId == null || !chatId.equals(receivedChat)) {
            answerCallback(query.get("id").getAsString(), "Нет доступа.");
            return;
        }
        String[] parts = query.get("data").getAsString().split(":");
        if (parts.length == 3 && parts[0].equals("pmhist")) {
            try {
                long guildId = Long.parseLong(parts[1]);
                long userId = Long.parseLong(parts[2]);
                answerCallback(query.get("id").getAsString(), "Загружаю историю сообщений…");
                sender.execute(() -> sendPrivateMessageHistory(guildId, userId));
            } catch (Exception e) {
                answerCallback(query.get("id").getAsString(), "Не удалось открыть историю.");
            }
            return;
        }
        if (parts.length != 3 || jda == null) {
            answerCallback(query.get("id").getAsString(), "Не удалось выполнить действие.");
            return;
        }
        try {
            long guildId = Long.parseLong(parts[1]);
            long userId = Long.parseLong(parts[2]);
            Guild guild = jda.getGuildById(guildId);
            if (guild == null) {
                answerCallback(query.get("id").getAsString(), "Сервер недоступен.");
            } else if (parts[0].equals("unban")) {
                guild.unban(UserSnowflake.fromId(userId)).reason("Запрошено из личного Telegram-журнала")
                        .queue(
                                ignored -> answerCallback(query.get("id").getAsString(), "Пользователь разбанен."),
                                error -> answerCallback(query.get("id").getAsString(), "Не удалось разбанить: " + error.getMessage()));
            } else if (parts[0].equals("history")) {
                answerCallback(query.get("id").getAsString(), "Ищу последние действия модерации…");
                sender.execute(() -> sendHistory(guild, userId));
            } else {
                answerCallback(query.get("id").getAsString(), "Неизвестное действие.");
            }
        } catch (Exception e) {
            answerCallback(query.get("id").getAsString(), "Не удалось выполнить действие.");
        }
    }

    /** Sends the paired administrator a photo card for a reply to an admin DM. */
    public void sendPrivateMessageReply(Storage.PrivateMessage message) {
        String destination = chatId;
        if (destination == null || token == null) return;
        sender.execute(() -> {
            try {
                String sentAt = MOSCOW_TIME.format(Instant.ofEpochMilli(message.sentAt));
                String repliedAt = MOSCOW_TIME.format(Instant.ofEpochMilli(message.repliedAt));
                long minutes = Math.max(0, Duration.ofMillis(message.repliedAt - message.sentAt).toMinutes());
                String elapsed = minutes == 0 ? "меньше минуты" : minutes + " мин.";
                String caption = "<b>" + escape(message.recipientName) + " → "
                        + escape(message.senderName) + "</b>\n"
                        + "<b>Discord • " + escape(message.guildName) + "</b>\n"
                        + (message.subject == null || message.subject.isBlank() ? ""
                        : "<b>Тема:</b> " + tag(message.subject) + "\n")
                        + "<b>Ты писал • " + sentAt + "</b>\n<blockquote>"
                        + tag(limitCodePoints(message.message, 175)) + "</blockquote>\n"
                        + "<b>Ответ • " + repliedAt + "</b>\n"
                        + (message.replySubject == null || message.replySubject.isBlank()
                        ? "" : "<b>Тема ответа:</b> " + tag(message.replySubject) + "\n")
                        + "<blockquote><b>"
                        + tag(limitCodePoints(message.reply, 175)) + "</b></blockquote>\n"
                        + "<b>Ответили за " + elapsed + "</b>\n#личные_сообщения #ответ";
                String[][] buttons = {{
                        "Профиль", "https://discord.com/users/" + message.recipientId,
                        "История", "pmhist:" + message.guildId + ":" + message.recipientId
                }};
                sendPhotoCard(destination, caption, buttons);
            } catch (Exception e) {
                System.err.println("Не удалось отправить ответ участника в Telegram: " + e.getMessage());
            }
        });
    }

    private void sendPrivateMessageHistory(long guildId, long userId) {
        List<Storage.PrivateMessage> history = storage.getPrivateMessageHistory(guildId, userId);
        if (history.isEmpty()) {
            sendPlain("История личных сообщений для этого участника пока пуста.");
            return;
        }
        StringBuilder chunk = new StringBuilder("<b>История личных сообщений</b>\n\n");
        for (Storage.PrivateMessage message : history) {
            StringBuilder entry = new StringBuilder()
                    .append("<b>").append(MOSCOW_TIME.format(Instant.ofEpochMilli(message.sentAt))).append("</b>\n")
                    .append("<b>Администрация").append(message.subject == null || message.subject.isBlank()
                            ? "" : " • " + tag(message.subject)).append("</b>\n")
                    .append("<blockquote>").append(tag(message.message)).append("</blockquote>\n");
            if (message.reply != null && message.repliedAt != null) {
                entry.append("<b>Ответ участника • ")
                        .append(MOSCOW_TIME.format(Instant.ofEpochMilli(message.repliedAt))).append("</b>\n")
                        .append(message.replySubject == null || message.replySubject.isBlank()
                                ? "" : "<b>Тема:</b> " + tag(message.replySubject) + "\n")
                        .append("<blockquote>").append(tag(message.reply)).append("</blockquote>\n");
            } else {
                entry.append("<i>Ответа пока нет</i>\n");
            }
            entry.append("\n");
            if (chunk.length() + entry.length() > 3400) {
                sendPlain(chunk.toString());
                chunk = new StringBuilder();
            }
            chunk.append(entry);
        }
        if (!chunk.isEmpty()) sendPlain(chunk.toString());
    }

    private void sendPhotoCard(String destination, String caption, String[][] buttons)
            throws IOException, InterruptedException {
        byte[] image;
        try (var input = TelegramLogger.class.getResourceAsStream("/telegram/pm-reply-card.png")) {
            if (input == null) throw new IOException("Не найдена картинка карточки ответа.");
            image = input.readAllBytes();
        }
        String boundary = "----BoostBot" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeFormField(body, boundary, "chat_id", destination);
        writeFormField(body, boundary, "caption", caption);
        writeFormField(body, boundary, "parse_mode", "HTML");
        if (buttons != null && buttons.length > 0) {
            JsonObject markup = new JsonObject();
            JsonArray rows = new JsonArray();
            for (String[] row : buttons) {
                JsonArray items = new JsonArray();
                for (int i = 0; i + 1 < row.length; i += 2) {
                    JsonObject button = new JsonObject();
                    button.addProperty("text", row[i]);
                    String value = row[i + 1];
                    if (value.startsWith("https://")) button.addProperty("url", value);
                    else button.addProperty("callback_data", value);
                    items.add(button);
                }
                rows.add(items);
            }
            markup.add("inline_keyboard", rows);
            writeFormField(body, boundary, "reply_markup", GSON.toJson(markup));
        }
        body.write(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"photo\"; filename=\"pm-reply-card.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(image);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot" + token + "/sendPhoto"))
                .timeout(Duration.ofSeconds(35))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
        checkResponse(http.send(request, HttpResponse.BodyHandlers.ofString()));
    }

    private static void writeFormField(ByteArrayOutputStream body, String boundary, String name, String value)
            throws IOException {
        body.write(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + value + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    private static String limitCodePoints(String value, int limit) {
        if (value == null) return "";
        int count = value.codePointCount(0, value.length());
        if (count <= limit) return value;
        return value.substring(0, value.offsetByCodePoints(0, limit)) + "…";
    }

    private void sendHistory(Guild guild, long userId) {
        try {
            List<String> lines = new ArrayList<>();
            for (AuditLogEntry entry : guild.retrieveAuditLogs().limit(100).complete()) {
                if (entry.getTargetIdLong() == userId) {
                    String reason = entry.getReason() == null || entry.getReason().isBlank()
                            ? "причина не указана" : entry.getReason();
                    lines.add("• " + escape(entry.getType().name()) + " — "
                            + escape(entry.getUser() == null ? "модератор неизвестен" : entry.getUser().getName())
                            + ": " + escape(reason));
                    if (lines.size() == 8) break;
                }
            }
            sendPlain(lines.isEmpty() ? "История модерации не найдена." : "<b>Последние действия</b>\n" + String.join("\n", lines));
        } catch (Exception e) {
            sendPlain("Не удалось прочитать журнал аудита. Проверьте у бота право «Просмотр журнала аудита».");
        }
    }

    private void answerCallback(String callbackId, String text) {
        try {
            JsonObject params = new JsonObject();
            params.addProperty("callback_query_id", callbackId);
            params.addProperty("text", text);
            api("answerCallbackQuery", params);
        } catch (Exception e) {
            System.err.println("Не удалось ответить на кнопку Telegram.");
        }
    }

    private void sendPlain(String text) {
        try {
            JsonObject params = new JsonObject();
            params.addProperty("chat_id", chatId);
            params.addProperty("text", text);
            params.addProperty("parse_mode", "HTML");
            api("sendMessage", params);
        } catch (Exception e) {
            System.err.println("Не удалось отправить ответ в Telegram.");
        }
    }

    private JsonObject api(String method, JsonObject params) throws IOException, InterruptedException {
        String url = "https://api.telegram.org/bot" + token + "/" + method;
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(35))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(params)))
                .build();
        return checkResponse(http.send(request, HttpResponse.BodyHandlers.ofString()));
    }

    private static JsonObject checkResponse(HttpResponse<String> response) throws IOException {
        JsonObject json = GSON.fromJson(response.body(), JsonObject.class);
        if (response.statusCode() / 100 != 2 || json == null || !json.has("ok") || !json.get("ok").getAsBoolean()) {
            String description = json != null && json.has("description") ? json.get("description").getAsString() : "HTTP " + response.statusCode();
            throw new IOException("Telegram API: " + description);
        }
        return json;
    }

    public static String escape(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    public static String tag(String value) {
        if (value == null || value.isBlank()) return "—";
        return escape(value.length() > 800 ? value.substring(0, 800) + "…" : value);
    }

    @Override
    public synchronized void close() {
        closed = true;
        if (pollThread != null) pollThread.interrupt();
        sender.shutdownNow();
    }
}
