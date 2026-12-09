package bot.boost;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.MessageEmbed;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Builds the boost status embed. */
public final class BoostEmbed {

    public static final int DEFAULT_GOAL = 14; // boosts needed for level 3
    private static final int COLOR = 0xF5C518;
    private static final int BAR_LENGTH = 16;
    private static final int MAX_LISTED = 10;
    private static final int FIELD_LIMIT = 1024;

    private BoostEmbed() {}

    public static MessageEmbed build(Guild guild, int goal) {
        int count = guild.getBoostCount();
        int safeGoal = Math.max(1, goal);
        int percent = (int) Math.min(100, Math.floor(count * 100.0 / safeGoal));

        StringBuilder desc = new StringBuilder();
        desc.append("# ").append(count).append('/').append(safeGoal).append('\n');
        desc.append(progressBar(percent)).append("  **").append(percent).append("%**\n");
        if (count >= safeGoal) {
            desc.append("Цель достигнута!");
        } else {
            int left = safeGoal - count;
            desc.append("До цели осталось ").append(left).append(' ').append(plural(left, "буст", "буста", "бустов"));
        }

        EmbedBuilder eb = new EmbedBuilder()
                .setColor(COLOR)
                .setTitle("Бусты сервера " + guild.getName())
                .setDescription(desc.toString())
                .addField("Уровень", levelText(guild.getBoostTier().getKey(), count), false)
                .addField("Бустеры", boostersText(guild), false)
                .setFooter("Обновлено")
                .setTimestamp(Instant.now());

        if (guild.getIconUrl() != null) {
            eb.setThumbnail(guild.getIconUrl() + "?size=256");
        }
        return eb.build();
    }

    private static String progressBar(int percent) {
        int filled = (int) Math.round(percent / 100.0 * BAR_LENGTH);
        return "`" + "█".repeat(filled) + "░".repeat(BAR_LENGTH - filled) + "`";
    }

    private static String levelText(int tier, int count) {
        return switch (tier) {
            case 3 -> "Уровень 3 (максимальный)";
            case 2 -> "Уровень 2 · до 3 уровня ещё " + (14 - count) + " " + plural(14 - count, "буст", "буста", "бустов");
            case 1 -> "Уровень 1 · до 2 уровня ещё " + (7 - count) + " " + plural(7 - count, "буст", "буста", "бустов");
            default -> "Без уровня · до 1 уровня ещё " + Math.max(0, 2 - count) + " " + plural(Math.max(0, 2 - count), "буст", "буста", "бустов");
        };
    }

    private static String boostersText(Guild guild) {
        List<Member> boosters = new ArrayList<>(guild.getBoosters());
        if (boosters.isEmpty()) return "Пока никто не бустит сервер.";
        boosters.sort(Comparator.comparing(Member::getTimeBoosted));

        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (Member m : boosters) {
            if (shown >= MAX_LISTED) break;
            OffsetDateTime since = m.getTimeBoosted();
            long sinceUnix = since.toEpochSecond();
            long renewUnix = nextRenewal(since).toEpochSecond();
            String line = m.getAsMention() + " — с <t:" + sinceUnix + ":D> · продление ≈ <t:" + renewUnix + ":R>\n";
            String tail = "…и ещё " + (boosters.size() - shown - 1);
            if (sb.length() + line.length() + tail.length() + 1 > FIELD_LIMIT) break;
            sb.append(line);
            shown++;
        }
        int rest = boosters.size() - shown;
        if (rest > 0) sb.append("…и ещё ").append(rest);
        return sb.toString().trim();
    }

    /** Next monthly anniversary of the boost start that is in the future. Discord bills boosts monthly. */
    static OffsetDateTime nextRenewal(OffsetDateTime since) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime start = since.withOffsetSameInstant(ZoneOffset.UTC);
        long months = java.time.temporal.ChronoUnit.MONTHS.between(start, now);
        OffsetDateTime next = start.plusMonths(months);
        while (!next.isAfter(now)) {
            months++;
            next = start.plusMonths(months);
        }
        return next;
    }

    static String plural(int n, String one, String few, String many) {
        int n10 = n % 10, n100 = n % 100;
        if (n10 == 1 && n100 != 11) return one;
        if (n10 >= 2 && n10 <= 4 && (n100 < 12 || n100 > 14)) return few;
        return many;
    }
}
