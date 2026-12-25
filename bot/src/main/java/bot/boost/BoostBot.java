package bot.boost;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.OnlineStatus;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.ChunkingFilter;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.interactions.commands.build.CommandData;

import java.nio.file.Files;
import java.nio.file.Path;

public final class BoostBot {

    private static final String TOKEN_PLACEHOLDER = "ВСТАВЬТЕ_СЮДА_ТОКЕН";

    public static void main(String[] args) throws Exception {
        String token = null;
        // Different hostings name the token variable differently
        for (String key : new String[]{"DISCORD_BOT_TOKEN", "BOT_TOKEN", "DISCORD_TOKEN", "TOKEN"}) {
            String v = System.getenv(key);
            if (v != null && !v.isBlank()) { token = v.trim(); break; }
        }
        if (token == null) token = BotCredentials.get("DISCORD_BOT_TOKEN");
        // Or from token.txt next to the jar (the file holds just the token)
        if (token == null) {
            Path file = Path.of("token.txt");
            if (Files.exists(file)) {
                String v = Files.readString(file).trim();
                if (!v.isEmpty() && !v.equals(TOKEN_PLACEHOLDER)) token = v;
            }
        }
        if (token == null) {
            System.err.println("Токен бота не задан. Вставьте его в файл token.txt рядом с ботом "
                    + "или в переменную DISCORD_BOT_TOKEN.");
            System.exit(1);
        }

        Storage storage = new Storage(Path.of("data", "settings.json"));
        BoostListener listener = new BoostListener(storage);
        TelegramLogger telegramLogger = new TelegramLogger(Path.of("data", "telegram-chat-id.txt"), storage);
        listener.setTelegramLogger(telegramLogger);

        JDA jda = JDABuilder.createDefault(token)
                .enableIntents(GatewayIntent.GUILD_MEMBERS, GatewayIntent.MESSAGE_CONTENT,
                        GatewayIntent.GUILD_MODERATION, GatewayIntent.GUILD_VOICE_STATES)
                // Keep members cached so boosters are known without extra requests
                .setMemberCachePolicy(MemberCachePolicy.ALL)
                .setChunkingFilter(ChunkingFilter.ALL)
                .setStatus(OnlineStatus.IDLE)
                .setActivity(Activity.watching("бусты серверов LGV и More"))
                .addEventListeners(listener)
                .build();

        jda.updateCommands().addCommands(
                Commands.slash("boosts", "Отправить в этот канал сообщение с бустами (одно на сервер)")
                        .setGuildOnly(true)
                        .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.ADMINISTRATOR))
                        .addOption(OptionType.INTEGER, "цель", "Цель по количеству бустов", false),
                Commands.slash("deleteboost", "Удалить сообщение с бустами, чтобы отправить его в другой канал")
                        .setGuildOnly(true)
                        .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.ADMINISTRATOR)),
                Commands.slash("boosts-goal", "Задать цель по бустам для сервера")
                        .setGuildOnly(true)
                        .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.ADMINISTRATOR))
                        .addOption(OptionType.INTEGER, "цель", "Сколько бустов нужно", true),
                Commands.slash("role", "Снять с человека все роли")
                        .setGuildOnly(true)
                        .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.ADMINISTRATOR))
                        .addOption(OptionType.USER, "человек", "С кого снять роли", true),
                Commands.slash("roles", "Вернуть человеку роли, снятые командой /role")
                        .setGuildOnly(true)
                        .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.ADMINISTRATOR))
                        .addOption(OptionType.USER, "человек", "Кому вернуть роли", true),
                Commands.slash("telegram-link", "Подключить этот Discord к личным Telegram-логам")
                        .setGuildOnly(true)
                        .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.ADMINISTRATOR))
        ).queue();

        jda.awaitReady();
        for (Guild guild : jda.getGuilds()) registerPrivateMessageCommand(guild);
        telegramLogger.start(jda);
        GreenDigits.init(jda);
        listener.startAutoRefresh(jda);
        System.out.println("Бот запущен как " + jda.getSelfUser().getAsTag());
    }

    static void registerPrivateMessageCommand(Guild guild) {
        CommandData command = Commands.slash("pm", "Отправить участнику личное сообщение от администрации")
                .setGuildOnly(true)
                .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.ADMINISTRATOR))
                .addOptions(
                        new OptionData(OptionType.USER, "человек", "Кому написать", true),
                        new OptionData(OptionType.STRING, "сообщение", "Текст сообщения", true).setMaxLength(500),
                        new OptionData(OptionType.STRING, "тема", "Необязательная тема", false).setMaxLength(80));
        guild.upsertCommand(command).queue(
                ignored -> System.out.println("Команда /pm зарегистрирована на сервере " + guild.getName()),
                error -> System.err.println("Не удалось зарегистрировать /pm на сервере "
                        + guild.getName() + ": " + error.getMessage()));
    }
}
