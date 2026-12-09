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
    private static final int BAR_LENGTH = 10;
    public static final int PAGE_SIZE = 10;
    private static final int FIELD_LIMIT = 1024;

    private BoostEmbed() {}

    public static MessageEmbed build(Guild guild, int goal, int page) {
        int pages = pageCount(guild);
        page = Math.floorMod(page, pages);
        int count = guild.getBoostCount();
        int safeGoal = Math.max(1, goal);
        int percent = (int) Math.min(100, Math.floor(count * 100.0 / safeGoal));

        StringBuilder desc = new StringBuilder();
        desc.append("# ");
        if (count > safeGoal) desc.append("🟢 ");
        desc.append(count).append('/').append(safeGoal).append('\n');
        desc.append(progressBar(percent)).append("  **").append(percent).append("%**\n");
        if (count >= safeGoal) {
            desc.append("Цель достигнута!");
            if (count > safeGoal) {
                int extra = count - safeGoal;
                desc.append("\n🟢 **+").append(extra).append("** ").append(plural(extra, "буст", "буста", "бустов")).append(" сверх цели");
            }
        } else {
            int left = safeGoal - count;
            desc.append("До цели осталось ").append(left).append(' ').append(plural(left, "буст", "буста", "бустов"));
        }

        EmbedBuilder eb = new EmbedBuilder()
                .setColor(colorFor(percent))
                .setTitle("Бусты сервера " + guild.getName())
                .setDescription(desc.toString())
                .addField("Уровень", levelText(guild.getBoostTier().getKey(), count), false)
                .addField("Бустеры (" + guild.getBoosters().size() + ")", boostersText(guild, page), false)
                .setFooter(pages > 1 ? "Страница " + (page + 1) + "/" + pages + " • Обновлено" : "Обновлено")
                .setTimestamp(Instant.now());

        if (guild.getIconUrl() != null) {
            eb.setThumbnail(guild.getIconUrl() + "?size=256");
        }
        return eb.build();
    }

    /** Colored bar: red below half, yellow from half, green when the goal is reached. */
    private static String progressBar(int percent) {
        int filled = (int) Math.round(percent / 100.0 * BAR_LENGTH);
        String block = percent >= 100 ? "🟩" : percent >= 50 ? "🟨" : "🟥";
        return block.repeat(filled) + "⬛".repeat(BAR_LENGTH - filled);
    }

    private static int colorFor(int percent) {
        return percent >= 100 ? 0x57F287 : percent >= 50 ? 0xFEE75C : 0xED4245;
    }

    private static String levelText(int tier, int count) {
        return switch (tier) {
            case 3 -> "Уровень 3 (максимальный)";
            case 2 -> "Уровень 2 · до 3 уровня ещё " + (14 - count) + " " + plural(14 - count, "буст", "буста", "бустов");
            case 1 -> "Уровень 1 · до 2 уровня ещё " + (7 - count) + " " + plural(7 - count, "буст", "буста", "бустов");
            default -> "Без уровня · до 1 уровня ещё " + Math.max(0, 2 - count) + " " + plural(Math.max(0, 2 - count), "буст", "буста", "бустов");
        };
    }

    /** Number of booster pages (at least 1). */
    public static int pageCount(Guild guild) {
        int n = guild.getBoosters().size();
        return Math.max(1, (n + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    private static String boostersText(Guild guild, int page) {
        List<Member> boosters = new ArrayList<>(guild.getBoosters());
        if (boosters.isEmpty()) return "Пока никто не бустит сервер.";
        boosters.sort(Comparator.comparing(Member::getTimeBoosted));

        int from = page * PAGE_SIZE;
        int to = Math.min(boosters.size(), from + PAGE_SIZE);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            Member m = boosters.get(i);
            OffsetDateTime since = m.getTimeBoosted();
            String line = (i + 1) + ". " + m.getAsMention() + " — с <t:" + since.toEpochSecond() + ":D> · продление ≈ <t:"
                    + nextRenewal(since).toEpochSecond() + ":R>\n";
            if (sb.length() + line.length() > FIELD_LIMIT) break;
            sb.append(line);
        }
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
