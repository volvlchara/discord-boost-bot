package bot.boost;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.audit.ActionType;
import net.dv8tion.jda.api.audit.AuditLogEntry;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.channel.ChannelDeleteEvent;
import net.dv8tion.jda.api.events.guild.GuildBanEvent;
import net.dv8tion.jda.api.events.guild.GuildAuditLogEntryCreateEvent;
import net.dv8tion.jda.api.events.guild.GuildJoinEvent;
import net.dv8tion.jda.api.events.guild.GuildUnbanEvent;
import net.dv8tion.jda.api.events.guild.member.GuildMemberJoinEvent;
import net.dv8tion.jda.api.events.guild.member.GuildMemberRemoveEvent;
import net.dv8tion.jda.api.events.guild.member.GuildMemberRoleAddEvent;
import net.dv8tion.jda.api.events.guild.member.GuildMemberRoleRemoveEvent;
import net.dv8tion.jda.api.events.guild.member.update.GuildMemberUpdateTimeOutEvent;
import net.dv8tion.jda.api.events.guild.member.update.GuildMemberUpdateBoostTimeEvent;
import net.dv8tion.jda.api.events.guild.update.GuildUpdateBoostCountEvent;
import net.dv8tion.jda.api.events.guild.voice.GuildVoiceUpdateEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.interaction.ModalInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageDeleteEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.events.message.MessageUpdateEvent;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.interactions.components.text.TextInput;
import net.dv8tion.jda.api.interactions.components.text.TextInputStyle;
import net.dv8tion.jda.api.interactions.modals.Modal;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.requests.ErrorResponse;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * One boost message per server. /boosts posts it once; while it exists the command is blocked.
 * /deleteboost, deleting the message, or deleting its channel frees the command again.
 */
public final class BoostListener extends ListenerAdapter {

    private static final long REFRESH_MINUTES = 10;
    private static final DateTimeFormatter MOSCOW_TIME =
            DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.of("Europe/Moscow"));

    private final Storage storage;
    private volatile TelegramLogger telegram;
    /** Current booster page of each server's boost message. */
    private final Map<Long, Integer> pages = new ConcurrentHashMap<>();
    /** Message content seen during this process, used to create before/after edit and delete cards. */
    private final Map<Long, CachedMessage> messageCache = new LinkedHashMap<>(256, 0.75f, true);
    private final Map<String, AuditLogEntry> recentVoiceAudits = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

    private record CachedMessage(long authorId, String authorName, String content, String jumpUrl) {}

    public BoostListener(Storage storage) {
        this.storage = storage;
    }

    public void setTelegramLogger(TelegramLogger telegram) {
        this.telegram = telegram;
    }

    private int goalFor(Guild guild) {
        Integer g = storage.get(guild.getIdLong()).goal;
        return g != null ? g : BoostEmbed.DEFAULT_GOAL;
    }

    private void clearLive(long guildId) {
        Storage.GuildSettings s = storage.get(guildId);
        s.liveChannelId = null;
        s.liveMessageId = null;
        storage.save();
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        Guild guild = event.getGuild();
        Member member = event.getMember();
        if (guild == null || member == null) return;

        if (!member.hasPermission(Permission.ADMINISTRATOR)) {
            event.reply("Эту команду могут использовать только администраторы сервера.").setEphemeral(true).queue();
            return;
        }

        switch (event.getName()) {
            case "boosts" -> handleBoosts(event, guild);
            case "deleteboost" -> handleDelete(event, guild);
            case "role" -> handleRole(event, guild);
            case "roles" -> handleRestoreRoles(event, guild);
            case "pm" -> handlePrivateMessage(event, guild);
            case "telegram-link" -> handleTelegramLink(event);
            case "boosts-goal" -> {
                int goal = Math.max(1, event.getOption("цель").getAsInt());
                storage.get(guild.getIdLong()).goal = goal;
                storage.save();
                event.reply("Цель установлена: **" + goal + "** " + BoostEmbed.plural(goal, "буст", "буста", "бустов") + ".")
                        .setEphemeral(true).queue();
                refreshLive(guild);
            }
            default -> { }
        }
    }

    private void handleTelegramLink(SlashCommandInteractionEvent event) {
        TelegramLogger logger = telegram;
        if (logger == null || !logger.isConfigured()) {
            event.reply("Telegram не подключён: задайте TELEGRAM_BOT_TOKEN в настройках окружения бота.")
                    .setEphemeral(true).queue();
            return;
        }
        String code = logger.newPairingCode();
        event.reply("Откройте личный чат с вашим Telegram-ботом, нажмите Start и отправьте ему:\n"
                        + "`/start " + code + "`\nКод действует 10 минут.")
                .setEphemeral(true).queue();
    }

    private void handlePrivateMessage(SlashCommandInteractionEvent event, Guild guild) {
        Member target = event.getOption("человек").getAsMember();
        if (target == null) {
            event.reply("Выбери участника этого сервера.").setEphemeral(true).queue();
            return;
        }
        event.replyModal(buildPrivateMessageModal(
                "pmcompose:" + guild.getId() + ":" + target.getId(),
                "Новое сообщение участнику", "Сообщение", "Напиши личное сообщение участнику"))
                .queue();
    }

    private static Modal buildPrivateMessageModal(String id, String title, String bodyLabel, String bodyHint) {
        TextInput subject = TextInput.create("subject", "Тема", TextInputStyle.SHORT)
                .setPlaceholder("Например: вопрос по серверу")
                .setRequired(false)
                .setMaxLength(80)
                .build();
        TextInput body = TextInput.create("body", bodyLabel, TextInputStyle.PARAGRAPH)
                .setPlaceholder(bodyHint)
                .setRequired(true)
                .setMaxLength(500)
                .build();
        return Modal.create(id, title)
                .addComponents(ActionRow.of(subject), ActionRow.of(body))
                .build();
    }

    @Override
    public void onModalInteraction(ModalInteractionEvent event) {
        String id = event.getModalId();
        if (id.startsWith("pmcompose:")) {
            handlePrivateMessageCompose(event);
        } else if (id.startsWith("pmreply:")) {
            handlePrivateMessageReply(event);
        }
    }

    private void handlePrivateMessageCompose(ModalInteractionEvent event) {
        String[] parts = event.getModalId().split(":");
        Guild guild = event.getGuild();
        Member admin = event.getMember();
        if (parts.length != 3 || guild == null || admin == null
                || !admin.hasPermission(Permission.ADMINISTRATOR)
                || !guild.getId().equals(parts[1])) {
            event.reply("Не удалось проверить команду. Открой форму заново через `/pm`.")
                    .setEphemeral(true).queue();
            return;
        }
        Member target = guild.getMemberById(parts[2]);
        if (target == null || target.getUser().isBot()) {
            event.reply("Этого участника нет на сервере или это бот.")
                    .setEphemeral(true).queue();
            return;
        }

        String subject = event.getValue("subject") == null
                ? "" : event.getValue("subject").getAsString().trim();
        String body = event.getValue("body").getAsString().trim();
        if (body.isBlank()) {
            event.reply("Напиши текст сообщения.").setEphemeral(true).queue();
            return;
        }

        event.deferReply(true).queue();
        Storage.PrivateMessage message = new Storage.PrivateMessage();
        message.id = UUID.randomUUID().toString().replace("-", "");
        message.guildId = guild.getIdLong();
        message.recipientId = target.getIdLong();
        message.senderId = event.getUser().getIdLong();
        message.guildName = guild.getName();
        message.recipientName = target.getEffectiveName();
        message.senderName = event.getUser().getName();
        message.subject = subject;
        message.message = body;
        message.sentAt = System.currentTimeMillis();

        target.getUser().openPrivateChannel().queue(channel ->
                channel.sendMessageEmbeds(privateMessageEmbed(message))
                        .setComponents(privateMessageButtons(message))
                        .queue(sent -> {
                            storage.savePrivateMessage(message);
                            event.getHook().sendMessage("Личное сообщение отправлено "
                                    + target.getAsMention() + ".").queue();
                        }, error -> event.getHook().sendMessage(
                                "Не получилось отправить сообщение. Возможно, у участника закрыты личные сообщения.")
                                .queue()),
                error -> event.getHook().sendMessage(
                        "Не получилось открыть личные сообщения участника. Возможно, он запретил сообщения от ботов.")
                        .queue());
    }

    private static net.dv8tion.jda.api.entities.MessageEmbed privateMessageEmbed(Storage.PrivateMessage message) {
        EmbedBuilder embed = new EmbedBuilder()
                .setColor(0x6658E8)
                .setTitle("Новое сообщение от администрации сервера")
                .setDescription("Привет, **" + message.recipientName + "**!")
                .addField("Сервер", message.guildName, true)
                .addField("Отправил", message.senderName, true)
                .setFooter("Отправлено командой /pm • "
                        + MOSCOW_TIME.format(Instant.ofEpochMilli(message.sentAt)));
        if (message.subject != null && !message.subject.isBlank()) {
            embed.addField("Тема", message.subject, false);
        }
        embed.addField("Сообщение", message.message, false);
        return embed.build();
    }

    private static ActionRow privateMessageButtons(Storage.PrivateMessage message) {
        String prefix = "pm:" + message.guildId + ":" + message.id + ":";
        return ActionRow.of(
                Button.primary(prefix + "reply", "Ответить"),
                Button.secondary(prefix + "read", "Прочитано"));
    }

    private void handlePrivateMessageReply(ModalInteractionEvent event) {
        String[] parts = event.getModalId().split(":");
        if (parts.length != 3) {
            event.reply("Не удалось найти это сообщение.").setEphemeral(true).queue();
            return;
        }
        long guildId;
        try {
            guildId = Long.parseLong(parts[1]);
        } catch (NumberFormatException error) {
            event.reply("Не удалось найти это сообщение.").setEphemeral(true).queue();
            return;
        }
        Storage.PrivateMessage message = storage.getPrivateMessage(guildId, parts[2]);
        if (message == null || event.getUser().getIdLong() != message.recipientId) {
            event.reply("У тебя нет доступа к этому сообщению.").setEphemeral(true).queue();
            return;
        }
        if (message.reply != null) {
            event.reply("Ответ уже отправлен. Если нужно написать ещё, попроси администрацию отправить новое сообщение.")
                    .setEphemeral(true).queue();
            return;
        }
        String subject = event.getValue("subject") == null
                ? "" : event.getValue("subject").getAsString().trim();
        String body = event.getValue("body").getAsString().trim();
        if (body.isBlank()) {
            event.reply("Напиши текст ответа.").setEphemeral(true).queue();
            return;
        }

        if (!storage.recordPrivateMessageReply(guildId, message.id, subject, body, System.currentTimeMillis())) {
            event.reply("Ответ на это сообщение уже отправлен.").setEphemeral(true).queue();
            return;
        }
        message = storage.getPrivateMessage(guildId, message.id);

        event.reply("Ответ отправлен администрации сервера.").setEphemeral(true).queue();
        sendReplyToAdmin(event.getJDA(), message);
        TelegramLogger logger = telegram;
        if (logger != null) logger.sendPrivateMessageReply(message);
    }

    private static void sendReplyToAdmin(JDA jda, Storage.PrivateMessage message) {
        jda.retrieveUserById(message.senderId).queue(admin -> {
            EmbedBuilder embed = new EmbedBuilder()
                    .setColor(0x48B88A)
                    .setTitle("Ответ участника на личное сообщение")
                    .setDescription("Ответил **" + message.recipientName + "**")
                    .addField("Сервер", message.guildName, true)
                    .setFooter(MOSCOW_TIME.format(Instant.ofEpochMilli(message.repliedAt)));
            if (message.subject != null && !message.subject.isBlank()) {
                embed.addField("Тема сообщения", message.subject, false);
            }
            embed.addField("Ты отправил", message.message, false);
            if (message.replySubject != null && !message.replySubject.isBlank()) {
                embed.addField("Тема ответа", message.replySubject, false);
            }
            embed.addField("Ответ", message.reply, false);
            admin.openPrivateChannel().queue(channel ->
                    channel.sendMessageEmbeds(embed.build()).queue(null,
                            error -> System.err.println("Не удалось доставить ответ администратору в Discord.")),
                    error -> System.err.println("Не удалось открыть личные сообщения администратора."));
        }, error -> System.err.println("Не удалось найти администратора для личного ответа."));
    }

    private void log(String title, String body, String[][] buttons) {
        TelegramLogger logger = telegram;
        if (logger != null) logger.sendCard(title, body, buttons);
    }

    private static String profileButton(long userId) {
        return "https://discord.com/users/" + userId;
    }

    private static String userLink(User user) {
        return "<a href=\"https://discord.com/users/" + user.getId() + "\">"
                + TelegramLogger.escape(user.getName()) + "</a>";
    }

    private static String roleNames(List<net.dv8tion.jda.api.entities.Role> roles) {
        return TelegramLogger.tag(String.join(", ", roles.stream().map(r -> r.getName()).toList()));
    }

    @Override
    public void onGuildAuditLogEntryCreate(GuildAuditLogEntryCreateEvent event) {
        AuditLogEntry entry = event.getEntry();
        ActionType type = entry.getType();

        if (type == ActionType.MEMBER_VOICE_MOVE || type == ActionType.MEMBER_VOICE_KICK) {
            String key = voiceAuditKey(entry.getGuild().getIdLong(), entry.getTargetIdLong(), type);
            recentVoiceAudits.put(key, entry);
            scheduler.schedule(() -> recentVoiceAudits.remove(key, entry), 30, TimeUnit.SECONDS);
            return;
        }

        // These are already sent with richer gateway-event cards below.
        if (type == ActionType.KICK || type == ActionType.BAN || type == ActionType.UNBAN
                || type == ActionType.MEMBER_ROLE_UPDATE) return;
        if (type == ActionType.MEMBER_UPDATE
                && entry.getChangeByKey(net.dv8tion.jda.api.audit.AuditLogKey.MEMBER_TIME_OUT) != null) return;

        log(AuditCardFormatter.title(entry), AuditCardFormatter.body(entry), null);
    }

    private static String voiceAuditKey(long guildId, long memberId, ActionType type) {
        return guildId + ":" + memberId + ":" + type.name();
    }

    @Override
    public void onGuildVoiceUpdate(GuildVoiceUpdateEvent event) {
        // Wait briefly for Discord's matching audit-log entry to arrive before sending the card.
        scheduler.schedule(() -> logVoiceUpdate(event), 1, TimeUnit.SECONDS);
    }

    private void logVoiceUpdate(GuildVoiceUpdateEvent event) {
        var member = event.getMember();
        var left = event.getChannelLeft();
        var joined = event.getChannelJoined();
        AuditLogEntry audit = null;

        if (left != null && joined != null) {
            audit = recentVoiceAudits.remove(voiceAuditKey(event.getGuild().getIdLong(),
                    member.getIdLong(), ActionType.MEMBER_VOICE_MOVE));
            if (audit == null) audit = latestAudit(event.getGuild(), ActionType.MEMBER_VOICE_MOVE, member.getIdLong());
        } else if (left != null) {
            audit = recentVoiceAudits.remove(voiceAuditKey(event.getGuild().getIdLong(),
                    member.getIdLong(), ActionType.MEMBER_VOICE_KICK));
            if (audit == null) audit = latestAudit(event.getGuild(), ActionType.MEMBER_VOICE_KICK, member.getIdLong());
        }

        String title;
        if (left == null) title = "Участник подключился к голосовому каналу";
        else if (joined == null && audit != null) title = "Участника отключили от голосового канала";
        else if (joined == null) title = "Участник вышел из голосового канала";
        else if (audit != null) title = "Участника переместили в голосовой канал";
        else title = "Участник переместился в голосовой канал";

        StringBuilder body = new StringBuilder()
                .append("<b>Discord • ").append(TelegramLogger.escape(event.getGuild().getName())).append("</b>\n")
                .append("<b>Участник</b>\n").append(userLink(member.getUser())).append("\n");
        if (left != null) {
            body.append("<b>Из канала</b>\n#").append(TelegramLogger.escape(left.getName())).append("\n");
        }
        if (joined != null) {
            body.append("<b>В канал</b>\n#").append(TelegramLogger.escape(joined.getName())).append("\n");
        }
        if (audit != null) body.append(moderatorLine(audit)).append("\n");
        body.append("#голосовой #аудит");
        log(title, body.toString(), new String[][]{{"Профиль", profileButton(member.getIdLong())}});
    }

    private AuditLogEntry latestAudit(Guild guild, ActionType type, long targetId) {
        return latestAudit(guild, type, targetId, null);
    }

    private AuditLogEntry latestAudit(Guild guild, ActionType type, long targetId,
                                      net.dv8tion.jda.api.audit.AuditLogKey requiredChange) {
        try {
            for (AuditLogEntry entry : guild.retrieveAuditLogs().type(type).limit(5).complete()) {
                if (entry.getTargetIdLong() == targetId
                        && Math.abs(System.currentTimeMillis() - entry.getTimeCreated().toEpochSecond() * 1000L) < 20_000
                        && (requiredChange == null || entry.getChangeByKey(requiredChange) != null)) {
                    return entry;
                }
            }
        } catch (Exception e) {
            System.err.println("Не удалось прочитать журнал аудита на " + guild.getName() + ".");
        }
        return null;
    }

    private static String moderatorLine(AuditLogEntry entry) {
        if (entry == null) return "<b>Модератор</b>\nне определён";
        String reason = entry.getReason() == null || entry.getReason().isBlank() ? "не указана" : entry.getReason();
        return "<b>Модератор</b>\n" + (entry.getUser() == null ? "неизвестен" : userLink(entry.getUser()))
                + "\n<b>Причина</b>\n<blockquote>" + TelegramLogger.tag(reason) + "</blockquote>";
    }

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        if (!event.isFromGuild() || event.getAuthor().isBot() || event.getAuthor().isSystem()) return;
        var message = event.getMessage();
        CachedMessage cached = new CachedMessage(event.getAuthor().getIdLong(), event.getAuthor().getName(),
                message.getContentRaw(), message.getJumpUrl());
        synchronized (messageCache) {
            messageCache.put(message.getIdLong(), cached);
            while (messageCache.size() > 5000) {
                messageCache.remove(messageCache.keySet().iterator().next());
            }
        }
    }

    @Override
    public void onMessageUpdate(MessageUpdateEvent event) {
        if (!event.isFromGuild() || event.getAuthor().isBot()) return;
        var message = event.getMessage();
        CachedMessage before;
        synchronized (messageCache) {
            before = messageCache.put(message.getIdLong(), new CachedMessage(
                    event.getAuthor().getIdLong(), event.getAuthor().getName(),
                    message.getContentRaw(), message.getJumpUrl()));
        }
        String oldText = before == null ? "Старый текст недоступен (бот не видел сообщение до изменения)."
                : before.content().isBlank() ? "пусто" : before.content();
        String newText = message.getContentRaw().isBlank() ? "пусто" : message.getContentRaw();
        String channel = event.getGuildChannel() == null ? "неизвестен" : event.getGuildChannel().getName();
        String body = "<b>Discord • " + TelegramLogger.escape(event.getGuild().getName()) + "</b>\n"
                + "<b>Автор</b>\n" + userLink(event.getAuthor()) + "\n"
                + "<b>Канал</b>\n#" + TelegramLogger.escape(channel) + "\n"
                + "<blockquote><b>БЫЛО</b>\n" + TelegramLogger.tag(oldText) + "</blockquote>\n"
                + "<blockquote><b>СТАЛО</b>\n" + TelegramLogger.tag(newText) + "</blockquote>\n"
                + "#изменение #сделал_" + TelegramLogger.escape(event.getAuthor().getName());
        log("Сообщение изменено", body, new String[][]{{"Перейти", message.getJumpUrl()},
                {"Профиль", profileButton(event.getAuthor().getIdLong())}});
    }

    private void handleBoosts(SlashCommandInteractionEvent event, Guild guild) {
        if (!(event.getChannel() instanceof TextChannel channel)) {
            event.reply("Эту команду можно использовать только в текстовом канале.").setEphemeral(true).queue();
            return;
        }
        event.deferReply(true).queue();

        Storage.GuildSettings s = storage.get(guild.getIdLong());
        TextChannel existingChannel = s.liveChannelId != null ? guild.getTextChannelById(s.liveChannelId) : null;

        if (existingChannel == null || s.liveMessageId == null) {
            post(event, guild, channel);
            return;
        }
        // Make sure the old message still exists; if someone deleted it, allow posting again.
        existingChannel.retrieveMessageById(s.liveMessageId).queue(
                msg -> event.getHook().sendMessage("Сообщение с бустами уже есть в " + existingChannel.getAsMention()
                        + ". Чтобы отправить его в другой канал, сначала удалите его командой `/deleteboost`.").queue(),
                err -> {
                    if (err instanceof ErrorResponseException e && e.getErrorResponse() == ErrorResponse.UNKNOWN_MESSAGE) {
                        clearLive(guild.getIdLong());
                        post(event, guild, channel);
                    } else {
                        event.getHook().sendMessage("Не получилось проверить старое сообщение: " + err.getMessage()).queue();
                    }
                });
    }

    private void post(SlashCommandInteractionEvent event, Guild guild, TextChannel channel) {
        OptionMapping opt = event.getOption("цель");
        if (opt != null) {
            storage.get(guild.getIdLong()).goal = Math.max(1, opt.getAsInt());
            storage.save();
        }
        pages.put(guild.getIdLong(), 0);
        channel.sendMessageEmbeds(BoostEmbed.build(guild, goalFor(guild), 0)).setComponents(ServerLinks.rows(BoostEmbed.pageCount(guild))).queue(msg -> {
            Storage.GuildSettings s = storage.get(guild.getIdLong());
            s.liveChannelId = channel.getIdLong();
            s.liveMessageId = msg.getIdLong();
            storage.save();
            event.getHook().sendMessage("Готово! Сообщение с бустами будет обновляться автоматически.").queue();
        }, err -> event.getHook().sendMessage("Не получилось отправить сообщение: " + err.getMessage()).queue());
    }

    /** Removes every role the bot is allowed to remove from the chosen member. */
    private void handleRole(SlashCommandInteractionEvent event, Guild guild) {
        Member target = event.getOption("человек").getAsMember();
        if (target == null) {
            event.reply("Этого человека нет на сервере.").setEphemeral(true).queue();
            return;
        }
        Member self = guild.getSelfMember();
        if (!self.hasPermission(Permission.MANAGE_ROLES)) {
            event.reply("У бота нет права «Управлять ролями».").setEphemeral(true).queue();
            return;
        }
        java.util.List<net.dv8tion.jda.api.entities.Role> removable = new java.util.ArrayList<>();
        java.util.List<String> skipped = new java.util.ArrayList<>();
        for (net.dv8tion.jda.api.entities.Role r : target.getRoles()) {
            if (r.isManaged()) continue; // roles of bots/boosts can't be removed by anyone
            if (self.canInteract(r)) removable.add(r); else skipped.add(r.getName());
        }
        if (removable.isEmpty() && skipped.isEmpty()) {
            event.reply("У " + target.getAsMention() + " нет ролей, которые можно снять.").setEphemeral(true).queue();
            return;
        }
        guild.modifyMemberRoles(target, java.util.List.of(), removable)
                .reason("/role от " + event.getUser().getName())
                .queue(ok -> {
                    // Remember the removed roles so /roles can return them later
                    Storage.GuildSettings s = storage.get(guild.getIdLong());
                    if (s.savedRoles == null) s.savedRoles = new java.util.HashMap<>();
                    java.util.List<Long> saved = s.savedRoles.computeIfAbsent(target.getIdLong(), k -> new java.util.ArrayList<>());
                    for (net.dv8tion.jda.api.entities.Role r : removable) {
                        if (!saved.contains(r.getIdLong())) saved.add(r.getIdLong());
                    }
                    storage.save();
                    String msg = "С " + target.getAsMention() + " снято ролей: **" + removable.size() + "**."
                            + " Вернуть их можно командой `/roles`.";
                    if (!skipped.isEmpty()) {
                        msg += "\nНе удалось снять (эти роли выше роли бота): " + String.join(", ", skipped)
                                + ". Перетащите роль бота выше в настройках сервера.";
                    }
                    event.reply(msg).setEphemeral(true).queue();
                }, err -> event.reply("Не получилось снять роли: " + err.getMessage()).setEphemeral(true).queue());
    }

    /** Gives back the roles that /role took away from the chosen member. */
    private void handleRestoreRoles(SlashCommandInteractionEvent event, Guild guild) {
        Member target = event.getOption("человек").getAsMember();
        if (target == null) {
            event.reply("Этого человека нет на сервере.").setEphemeral(true).queue();
            return;
        }
        Storage.GuildSettings s = storage.get(guild.getIdLong());
        java.util.List<Long> saved = s.savedRoles != null ? s.savedRoles.get(target.getIdLong()) : null;
        if (saved == null || saved.isEmpty()) {
            event.reply("У " + target.getAsMention() + " нет сохранённых ролей. Роли запоминаются, когда их снимают командой `/role`.")
                    .setEphemeral(true).queue();
            return;
        }
        Member self = guild.getSelfMember();
        if (!self.hasPermission(Permission.MANAGE_ROLES)) {
            event.reply("У бота нет права «Управлять ролями».").setEphemeral(true).queue();
            return;
        }
        java.util.List<net.dv8tion.jda.api.entities.Role> toAdd = new java.util.ArrayList<>();
        java.util.List<String> skipped = new java.util.ArrayList<>();
        int deleted = 0;
        for (Long id : saved) {
            net.dv8tion.jda.api.entities.Role r = guild.getRoleById(id);
            if (r == null) { deleted++; continue; } // the role was deleted from the server
            if (self.canInteract(r)) toAdd.add(r); else skipped.add(r.getName());
        }
        final int deletedCount = deleted;
        Runnable finish = () -> {
            // Keep only roles that could not be returned, so /roles can be tried again later
            java.util.List<Long> left = new java.util.ArrayList<>();
            for (String name : skipped) {
                for (Long id : saved) {
                    net.dv8tion.jda.api.entities.Role r = guild.getRoleById(id);
                    if (r != null && r.getName().equals(name) && !left.contains(id)) left.add(id);
                }
            }
            if (left.isEmpty()) s.savedRoles.remove(target.getIdLong()); else s.savedRoles.put(target.getIdLong(), left);
            storage.save();
            String msg = "Вернул " + target.getAsMention() + " ролей: **" + toAdd.size() + "**.";
            if (!skipped.isEmpty()) {
                msg += "\nНе удалось вернуть (эти роли выше роли бота): " + String.join(", ", skipped)
                        + ". Перетащите роль бота выше и снова введите `/roles`.";
            }
            if (deletedCount > 0) msg += "\nРолей, которые уже удалены с сервера: " + deletedCount + ".";
            event.reply(msg).setEphemeral(true).queue();
        };
        if (toAdd.isEmpty()) {
            finish.run();
            return;
        }
        guild.modifyMemberRoles(target, toAdd, java.util.List.of())
                .reason("/roles от " + event.getUser().getName())
                .queue(ok -> finish.run(),
                        err -> event.reply("Не получилось вернуть роли: " + err.getMessage()).setEphemeral(true).queue());
    }

    private void handleDelete(SlashCommandInteractionEvent event, Guild guild) {
        Storage.GuildSettings s = storage.get(guild.getIdLong());
        if (s.liveMessageId == null || s.liveChannelId == null) {
            event.reply("Сообщения с бустами сейчас нет. Можно отправить новое командой `/boosts`.").setEphemeral(true).queue();
            return;
        }
        TextChannel channel = guild.getTextChannelById(s.liveChannelId);
        long messageId = s.liveMessageId;
        clearLive(guild.getIdLong());
        if (channel != null) {
            channel.deleteMessageById(messageId).queue(null, err -> { });
        }
        event.reply("Сообщение с бустами удалено. Теперь `/boosts` можно использовать в любом канале.").setEphemeral(true).queue();
    }

    @Override
    public void onButtonInteraction(ButtonInteractionEvent event) {
        String id = event.getComponentId();
        if (id.startsWith("pm:")) {
            handlePrivateMessageButton(event, id);
            return;
        }
        if (!id.equals(ServerLinks.PREV_ID) && !id.equals(ServerLinks.NEXT_ID)) return;
        Guild guild = event.getGuild();
        if (guild == null) return;
        int total = BoostEmbed.pageCount(guild);
        int current = pages.getOrDefault(guild.getIdLong(), 0);
        int next = Math.floorMod(current + (id.equals(ServerLinks.NEXT_ID) ? 1 : -1), total);
        pages.put(guild.getIdLong(), next);
        event.editMessageEmbeds(BoostEmbed.build(guild, goalFor(guild), next))
                .setComponents(ServerLinks.rows(total)).queue();
    }

    private void handlePrivateMessageButton(ButtonInteractionEvent event, String componentId) {
        String[] parts = componentId.split(":");
        if (parts.length != 4) {
            event.reply("Эта кнопка устарела.").setEphemeral(true).queue();
            return;
        }
        long guildId;
        try {
            guildId = Long.parseLong(parts[1]);
        } catch (NumberFormatException error) {
            event.reply("Эта кнопка устарела.").setEphemeral(true).queue();
            return;
        }
        Storage.PrivateMessage message = storage.getPrivateMessage(guildId, parts[2]);
        if (message == null || event.getUser().getIdLong() != message.recipientId) {
            event.reply("У тебя нет доступа к этой кнопке.").setEphemeral(true).queue();
            return;
        }
        if (parts[3].equals("reply")) {
            if (message.reply != null) {
                event.reply("Ответ на это сообщение уже отправлен.").setEphemeral(true).queue();
                return;
            }
            event.replyModal(buildPrivateMessageModal(
                    "pmreply:" + guildId + ":" + message.id,
                    "Ответ администрации", "Твой ответ", "Напиши ответ для администрации"))
                    .queue();
        } else if (parts[3].equals("read")) {
            storage.markPrivateMessageRead(guildId, message.id);
            event.reply("Сообщение отмечено как прочитанное.").setEphemeral(true).queue();
        } else {
            event.reply("Неизвестное действие.").setEphemeral(true).queue();
        }
    }

    @Override
    public void onMessageDelete(MessageDeleteEvent event) {
        if (!event.isFromGuild()) return;
        CachedMessage cached;
        synchronized (messageCache) {
            cached = messageCache.remove(event.getMessageIdLong());
        }
        Storage.GuildSettings s = storage.get(event.getGuild().getIdLong());
        boolean isBoostStatusMessage = s.liveMessageId != null && s.liveMessageId == event.getMessageIdLong();
        if (!isBoostStatusMessage) {
            String channel = event.getGuildChannel() == null ? "неизвестен" : event.getGuildChannel().getName();
            String body = "<b>Discord • " + TelegramLogger.escape(event.getGuild().getName()) + "</b>\n"
                    + "<b>Автор</b>\n" + (cached == null ? "неизвестен" : TelegramLogger.escape(cached.authorName())) + "\n"
                    + "<b>Канал</b>\n#" + TelegramLogger.escape(channel) + "\n"
                    + "<blockquote><b>УДАЛЕНО</b>\n"
                    + TelegramLogger.tag(cached == null ? "Текст недоступен (бот не видел сообщение)." : cached.content())
                    + "</blockquote>";
            String[][] buttons = cached == null ? null : new String[][]{
                    {"Перейти", cached.jumpUrl()}, {"Профиль", profileButton(cached.authorId())}};
            log("Сообщение удалено", body, buttons);
        }
        if (s.liveMessageId != null && s.liveMessageId == event.getMessageIdLong()) {
            clearLive(event.getGuild().getIdLong());
        }
    }

    @Override
    public void onGuildMemberJoin(GuildMemberJoinEvent event) {
        Member member = event.getMember();
        String body = "<b>Discord • " + TelegramLogger.escape(event.getGuild().getName()) + "</b>\n"
                + "<b>Участник</b>\n" + userLink(member.getUser()) + "\n"
                + "<b>ID</b>\n<code>" + member.getId() + "</code>\n#вход #участник";
        log("Участник присоединился", body,
                new String[][]{{"Профиль", profileButton(member.getIdLong())}});
    }

    @Override
    public void onGuildJoin(GuildJoinEvent event) {
        BoostBot.registerPrivateMessageCommand(event.getGuild());
    }

    @Override
    public void onGuildMemberRemove(GuildMemberRemoveEvent event) {
        User user = event.getUser();
        AuditLogEntry kick = latestAudit(event.getGuild(), ActionType.KICK, user.getIdLong());
        String body = "<b>Discord • " + TelegramLogger.escape(event.getGuild().getName()) + "</b>\n"
                + "<b>Пользователь</b>\n" + userLink(user) + "\n"
                + "<b>ID</b>\n<code>" + user.getId() + "</code>\n"
                + (kick == null ? "#выход #участник" : moderatorLine(kick) + "\n#кик #модерация");
        log(kick == null ? "Участник вышел" : "Участник кикнут", body,
                new String[][]{{"Профиль", profileButton(user.getIdLong())}});
    }

    @Override
    public void onGuildBan(GuildBanEvent event) {
        User user = event.getUser();
        AuditLogEntry entry = latestAudit(event.getGuild(), ActionType.BAN, user.getIdLong());
        String body = "<b>Discord • " + TelegramLogger.escape(event.getGuild().getName()) + "</b>\n"
                + "<b>Пользователь</b>\n" + userLink(user) + "\n"
                + "<b>ID</b>\n<code>" + user.getId() + "</code>\n"
                + moderatorLine(entry) + "\n#бан #модерация";
        log("Участник забанен", body, new String[][]{
                {"Разбанить", "unban:" + event.getGuild().getId() + ":" + user.getId()},
                {"История", "history:" + event.getGuild().getId() + ":" + user.getId()}});
    }

    @Override
    public void onGuildUnban(GuildUnbanEvent event) {
        AuditLogEntry entry = latestAudit(event.getGuild(), ActionType.UNBAN, event.getUser().getIdLong());
        String body = "<b>Discord • " + TelegramLogger.escape(event.getGuild().getName()) + "</b>\n"
                + "<b>Пользователь</b>\n" + userLink(event.getUser()) + "\n"
                + moderatorLine(entry) + "\n#разбан #модерация";
        log("Участник разбанен", body, new String[][]{
                {"Профиль", profileButton(event.getUser().getIdLong())},
                {"История", "history:" + event.getGuild().getId() + ":" + event.getUser().getId()}});
    }

    @Override
    public void onGuildMemberRoleAdd(GuildMemberRoleAddEvent event) {
        AuditLogEntry audit = latestAudit(event.getGuild(), ActionType.MEMBER_ROLE_UPDATE,
                event.getUser().getIdLong());
        String body = "<b>Discord • " + TelegramLogger.escape(event.getGuild().getName()) + "</b>\n"
                + "<b>Участник</b>\n" + userLink(event.getMember().getUser()) + "\n"
                + "<b>Роли</b>\n" + roleNames(event.getRoles()) + "\n"
                + (audit == null ? "" : moderatorLine(audit) + "\n") + "#роль #добавлена";
        log("Роли выданы", body, new String[][]{{"Профиль", profileButton(event.getUser().getIdLong())}});
    }

    @Override
    public void onGuildMemberRoleRemove(GuildMemberRoleRemoveEvent event) {
        AuditLogEntry audit = latestAudit(event.getGuild(), ActionType.MEMBER_ROLE_UPDATE,
                event.getUser().getIdLong());
        String body = "<b>Discord • " + TelegramLogger.escape(event.getGuild().getName()) + "</b>\n"
                + "<b>Участник</b>\n" + userLink(event.getMember().getUser()) + "\n"
                + "<b>Роли</b>\n" + roleNames(event.getRoles()) + "\n"
                + (audit == null ? "" : moderatorLine(audit) + "\n") + "#роль #снята";
        log("Роли сняты", body, new String[][]{{"Профиль", profileButton(event.getUser().getIdLong())}});
    }

    @Override
    public void onGuildMemberUpdateTimeOut(GuildMemberUpdateTimeOutEvent event) {
        if (event.getNewTimeOutEnd() == null) return;
        String until = "<t:" + event.getNewTimeOutEnd().toEpochSecond() + ":F>";
        AuditLogEntry entry = latestAudit(event.getGuild(), ActionType.MEMBER_UPDATE, event.getUser().getIdLong(),
                net.dv8tion.jda.api.audit.AuditLogKey.MEMBER_TIME_OUT);
        String body = "<b>Discord • " + TelegramLogger.escape(event.getGuild().getName()) + "</b>\n"
                + "<b>Участник</b>\n" + userLink(event.getMember().getUser()) + "\n"
                + "<b>До</b>\n" + until + "\n" + moderatorLine(entry) + "\n#таймаут #модерация";
        log("Участнику выдан таймаут", body,
                new String[][]{{"Профиль", profileButton(event.getUser().getIdLong())}});
    }

    @Override
    public void onChannelDelete(ChannelDeleteEvent event) {
        if (!event.isFromGuild()) return;
        Storage.GuildSettings s = storage.get(event.getGuild().getIdLong());
        if (s.liveChannelId != null && s.liveChannelId == event.getChannel().getIdLong()) {
            clearLive(event.getGuild().getIdLong());
        }
    }

    @Override
    public void onGuildUpdateBoostCount(GuildUpdateBoostCountEvent event) {
        refreshLive(event.getGuild());
    }

    @Override
    public void onGuildMemberUpdateBoostTime(GuildMemberUpdateBoostTimeEvent event) {
        refreshLive(event.getGuild());
    }

    public void startAutoRefresh(JDA jda) {
        scheduler.scheduleAtFixedRate(() -> {
            for (Map.Entry<Long, Storage.GuildSettings> e : storage.all().entrySet()) {
                Guild guild = jda.getGuildById(e.getKey());
                if (guild != null) refreshLive(guild);
            }
        }, 0, REFRESH_MINUTES, TimeUnit.MINUTES);
    }

    private void refreshLive(Guild guild) {
        Storage.GuildSettings s = storage.get(guild.getIdLong());
        if (s.liveChannelId == null || s.liveMessageId == null) return;
        TextChannel channel = guild.getTextChannelById(s.liveChannelId);
        if (channel == null) {
            clearLive(guild.getIdLong());
            return;
        }
        long messageId = s.liveMessageId;
        int page = Math.floorMod(pages.getOrDefault(guild.getIdLong(), 0), BoostEmbed.pageCount(guild));
        channel.editMessageEmbedsById(messageId, BoostEmbed.build(guild, goalFor(guild), page)).setComponents(ServerLinks.rows(BoostEmbed.pageCount(guild))).queue(null, err -> {
            if (err instanceof ErrorResponseException e && e.getErrorResponse() == ErrorResponse.UNKNOWN_MESSAGE) {
                clearLive(guild.getIdLong());
            } else {
                System.err.println("Не удалось обновить сообщение на сервере " + guild.getName() + ": " + err.getMessage());
            }
        });
    }
}
