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

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Sends Discord moderation/message event cards to one paired Telegram private chat. */
public final class TelegramLogger implements AutoCloseable {
    private static final Gson GSON = new Gson();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path chatFile;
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
    private volatile boolean pairingComplete;
    private Thread pollThread;

    public TelegramLogger(Path chatFile) {
        this.chatFile = chatFile;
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
    }

    /** Create a short-lived code to pair the Telegram bot with the user's private chat. */
    public synchronized String newPairingCode() {
        if (token == null) return null;
        pendingCode = String.format("%06d", RANDOM.nextInt(1_000_000));
        pendingCodeExpiresAt = System.currentTimeMillis() + Duration.ofMinutes(10).toMillis();
        pairingComplete = false;
        if (pollThread == null || !pollThread.isAlive()) {
            pollThread = new Thread(this::pollUpdates, "telegram-pairing-poller");
            pollThread.setDaemon(true);
            pollThread.start();
        }
        return pendingCode;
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
        while (!closed && !pairingComplete && token != null) {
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
            pairingComplete = true;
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
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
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
