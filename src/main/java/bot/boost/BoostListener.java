package bot.boost;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.events.channel.ChannelDeleteEvent;
import net.dv8tion.jda.api.events.guild.member.update.GuildMemberUpdateBoostTimeEvent;
import net.dv8tion.jda.api.events.guild.update.GuildUpdateBoostCountEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageDeleteEvent;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.requests.ErrorResponse;

import java.util.Map;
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

    private final Storage storage;
    /** Current booster page of each server's boost message. */
    private final Map<Long, Integer> pages = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

    public BoostListener(Storage storage) {
        this.storage = storage;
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
                    String msg = "С " + target.getAsMention() + " снято ролей: **" + removable.size() + "**.";
                    if (!skipped.isEmpty()) {
                        msg += "\nНе удалось снять (эти роли выше роли бота): " + String.join(", ", skipped)
                                + ". Перетащите роль бота выше в настройках сервера.";
                    }
                    event.reply(msg).setEphemeral(true).queue();
                }, err -> event.reply("Не получилось снять роли: " + err.getMessage()).setEphemeral(true).queue());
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

    @Override
    public void onMessageDelete(MessageDeleteEvent event) {
        if (!event.isFromGuild()) return;
        Storage.GuildSettings s = storage.get(event.getGuild().getIdLong());
        if (s.liveMessageId != null && s.liveMessageId == event.getMessageIdLong()) {
            clearLive(event.getGuild().getIdLong());
        }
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
