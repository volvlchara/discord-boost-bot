package bot.boost;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.ChunkingFilter;
import net.dv8tion.jda.api.utils.MemberCachePolicy;

import java.nio.file.Path;

public final class BoostBot {

    public static void main(String[] args) throws Exception {
        String token = System.getenv("DISCORD_BOT_TOKEN");
        if (token == null || token.isBlank()) {
            System.err.println("DISCORD_BOT_TOKEN не задан. Добавьте токен бота в Secrets.");
            System.exit(1);
        }

        Storage storage = new Storage(Path.of("data", "settings.json"));
        BoostListener listener = new BoostListener(storage);

        JDA jda = JDABuilder.createDefault(token)
                .enableIntents(GatewayIntent.GUILD_MEMBERS)
                // Keep members cached so boosters are known without extra requests
                .setMemberCachePolicy(MemberCachePolicy.ALL)
                .setChunkingFilter(ChunkingFilter.ALL)
                .setActivity(Activity.watching("бусты сервера"))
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
                        .addOption(OptionType.INTEGER, "цель", "Сколько бустов нужно", true)
        ).queue();

        jda.awaitReady();
        listener.startAutoRefresh(jda);
        System.out.println("Бот запущен как " + jda.getSelfUser().getAsTag());
    }
}
