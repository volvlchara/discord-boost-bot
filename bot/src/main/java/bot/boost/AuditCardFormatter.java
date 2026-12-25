package bot.boost;

import net.dv8tion.jda.api.audit.ActionType;
import net.dv8tion.jda.api.audit.AuditLogChange;
import net.dv8tion.jda.api.audit.AuditLogEntry;
import net.dv8tion.jda.api.audit.TargetType;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel;

import java.util.Comparator;
import java.util.Map;
import java.util.stream.Collectors;

/** Formats Discord audit-log entries as compact Telegram cards. */
final class AuditCardFormatter {
    private AuditCardFormatter() {}

    static String title(AuditLogEntry entry) {
        return switch (entry.getType()) {
            case GUILD_UPDATE -> "Настройки сервера изменены";
            case CHANNEL_CREATE -> "Создан канал";
            case CHANNEL_UPDATE -> "Канал изменён";
            case CHANNEL_DELETE -> "Канал удалён";
            case CHANNEL_OVERRIDE_CREATE -> "Созданы права канала";
            case CHANNEL_OVERRIDE_UPDATE -> "Права канала изменены";
            case CHANNEL_OVERRIDE_DELETE -> "Права канала удалены";
            case KICK -> "Участник кикнут";
            case PRUNE -> "Участники исключены";
            case BAN -> "Участник забанен";
            case UNBAN -> "Участник разбанен";
            case MEMBER_UPDATE -> "Данные участника изменены";
            case MEMBER_ROLE_UPDATE -> "Роли участника изменены";
            case MEMBER_VOICE_MOVE -> "Участник перемещён в голосовом канале";
            case MEMBER_VOICE_KICK -> "Участник отключён от голосового канала";
            case BOT_ADD -> "Добавлен бот";
            case ROLE_CREATE -> "Создана роль";
            case ROLE_UPDATE -> "Роль изменена";
            case ROLE_DELETE -> "Роль удалена";
            case INVITE_CREATE -> "Создано приглашение";
            case INVITE_UPDATE -> "Приглашение изменено";
            case INVITE_DELETE -> "Приглашение удалено";
            case WEBHOOK_CREATE -> "Создан вебхук";
            case WEBHOOK_UPDATE -> "Вебхук изменён";
            case WEBHOOK_REMOVE -> "Вебхук удалён";
            case EMOJI_CREATE -> "Создан эмодзи";
            case EMOJI_UPDATE -> "Эмодзи изменён";
            case EMOJI_DELETE -> "Эмодзи удалён";
            case MESSAGE_CREATE -> "Сообщение опубликовано через интеграцию";
            case MESSAGE_UPDATE -> "Сообщение изменено модератором";
            case MESSAGE_DELETE -> "Сообщение удалено модератором";
            case MESSAGE_BULK_DELETE -> "Массовое удаление сообщений";
            case MESSAGE_PIN -> "Сообщение закреплено";
            case MESSAGE_UNPIN -> "Сообщение откреплено";
            case INTEGRATION_CREATE -> "Интеграция добавлена";
            case INTEGRATION_UPDATE -> "Интеграция изменена";
            case INTEGRATION_DELETE -> "Интеграция удалена";
            case STAGE_INSTANCE_CREATE -> "Создана сцена";
            case STAGE_INSTANCE_UPDATE -> "Сцена изменена";
            case STAGE_INSTANCE_DELETE -> "Сцена удалена";
            case SCHEDULED_EVENT_CREATE -> "Создано событие";
            case SCHEDULED_EVENT_UPDATE -> "Событие изменено";
            case SCHEDULED_EVENT_DELETE -> "Событие удалено";
            case STICKER_CREATE -> "Создан стикер";
            case STICKER_UPDATE -> "Стикер изменён";
            case STICKER_DELETE -> "Стикер удалён";
            case THREAD_CREATE -> "Создана ветка";
            case THREAD_UPDATE -> "Ветка изменена";
            case THREAD_DELETE -> "Ветка удалена";
            case APPLICATION_COMMAND_PRIVILEGES_UPDATE -> "Права команд изменены";
            case AUTO_MODERATION_RULE_CREATE -> "Создано правило автомодерации";
            case AUTO_MODERATION_RULE_UPDATE -> "Правило автомодерации изменено";
            case AUTO_MODERATION_RULE_DELETE -> "Правило автомодерации удалено";
            case AUTO_MODERATION_RULE_BLOCK_MESSAGE -> "Автомодерация заблокировала сообщение";
            case AUTO_MODERATION_FLAG_TO_CHANNEL -> "Автомодерация отправила отметку в канал";
            case AUTO_MODERATION_MEMBER_TIMEOUT -> "Автомодерация выдала таймаут";
            case VOICE_CHANNEL_STATUS_UPDATE -> "Статус голосового канала изменён";
            case VOICE_CHANNEL_STATUS_DELETE -> "Статус голосового канала удалён";
            case UNKNOWN -> "Действие Discord";
        };
    }

    static String body(AuditLogEntry entry) {
        Guild guild = entry.getGuild();
        StringBuilder body = new StringBuilder()
                .append("<b>Discord • ").append(TelegramLogger.escape(guild.getName())).append("</b>\n")
                .append("<b>Кто изменил</b>\n")
                .append(entry.getUser() == null
                        ? "<code>" + entry.getUserId() + "</code>"
                        : "<a href=\"https://discord.com/users/" + entry.getUserId() + "\">"
                                + TelegramLogger.escape(entry.getUser().getName()) + "</a>")
                .append("\n");

        String target = targetName(entry);
        if (!target.isBlank()) body.append("<b>Объект</b>\n").append(target).append("\n");

        if (entry.getReason() != null && !entry.getReason().isBlank()) {
            body.append("<b>Причина</b>\n<blockquote>")
                    .append(TelegramLogger.tag(entry.getReason()))
                    .append("</blockquote>\n");
        }

        String changes = entry.getChanges().values().stream()
                .sorted(Comparator.comparing(AuditLogChange::getKey))
                .limit(6)
                .map(change -> "<b>" + TelegramLogger.escape(keyLabel(change.getKey())) + "</b>\n"
                        + TelegramLogger.tag(shortValue(change.getOldValue())) + " → "
                        + TelegramLogger.tag(shortValue(change.getNewValue())))
                .collect(Collectors.joining("\n"));
        if (!changes.isBlank()) body.append("<blockquote>").append(changes).append("</blockquote>\n");

        String options = entry.getOptions().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .limit(5)
                .map(option -> TelegramLogger.escape(keyLabel(option.getKey())) + ": "
                        + TelegramLogger.tag(shortValue(resolveOption(guild, option.getKey(), option.getValue()))))
                .collect(Collectors.joining("\n"));
        if (!options.isBlank()) body.append("<b>Дополнительно</b>\n").append(options).append("\n");

        body.append("#аудит #").append(entry.getType().name().toLowerCase());
        return body.toString();
    }

    private static String targetName(AuditLogEntry entry) {
        long id = entry.getTargetIdLong();
        if (id == 0) return "";
        Guild guild = entry.getGuild();
        return switch (entry.getTargetType()) {
            case GUILD -> TelegramLogger.escape(guild.getName());
            case MEMBER -> {
                var member = guild.getMemberById(id);
                yield member == null ? "<code>" + id + "</code>"
                        : "<a href=\"https://discord.com/users/" + id + "\">"
                                + TelegramLogger.escape(member.getUser().getName()) + "</a>";
            }
            case CHANNEL, THREAD, STAGE_INSTANCE -> {
                GuildChannel channel = guild.getGuildChannelById(id);
                yield channel == null ? "<code>" + id + "</code>"
                        : "#" + TelegramLogger.escape(channel.getName());
            }
            case ROLE -> {
                var role = guild.getRoleById(id);
                yield role == null ? "<code>" + id + "</code>"
                        : TelegramLogger.escape(role.getName());
            }
            case EMOJI -> {
                var emoji = guild.getEmojiById(id);
                yield emoji == null ? "<code>" + id + "</code>"
                        : TelegramLogger.escape(emoji.getName());
            }
            default -> "<code>" + id + "</code>";
        };
    }

    private static String resolveOption(Guild guild, String key, Object value) {
        if (value == null) return "—";
        if (key.endsWith("channel_id")) {
            try {
                GuildChannel channel = guild.getGuildChannelById(Long.parseLong(value.toString()));
                if (channel != null) return "#" + channel.getName();
            } catch (NumberFormatException ignored) {
                // Keep the raw value below when Discord sends a non-numeric channel reference.
            }
        }
        return value.toString();
    }

    private static String keyLabel(String key) {
        return switch (key) {
            case "name" -> "Название";
            case "topic" -> "Описание";
            case "description" -> "Описание";
            case "permission_overwrites" -> "Права";
            case "permissions" -> "Разрешения";
            case "position" -> "Позиция";
            case "color" -> "Цвет";
            case "hoist" -> "Отдельное отображение";
            case "mentionable" -> "Упоминание роли";
            case "nick" -> "Никнейм";
            case "communication_disabled_until" -> "Таймаут до";
            case "channel_id" -> "Канал";
            case "count" -> "Количество";
            case "delete_member_days" -> "Дней неактивности";
            default -> key.replace('_', ' ');
        };
    }

    private static String shortValue(Object value) {
        if (value == null) return "—";
        String text = value.toString();
        return text.length() > 180 ? text.substring(0, 180) + "…" : text;
    }
}
