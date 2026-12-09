package bot.boost;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Icon;
import net.dv8tion.jda.api.entities.emoji.ApplicationEmoji;

import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Discord can't color text inside an embed, so green numbers are shown as images:
 * bundled PNGs (resources/digits/0-9.png) uploaded once as the bot's own emojis boost_g0 … boost_g9.
 */
public final class GreenDigits {

    private static final String PREFIX = "boost_g";
    private static final Map<Character, String> EMOJI = new HashMap<>();

    private GreenDigits() {}

    /** Load existing digit emojis or create missing ones. On failure numbers stay plain text. */
    public static void init(JDA jda) {
        try {
            List<ApplicationEmoji> existing = jda.retrieveApplicationEmojis().complete();
            for (ApplicationEmoji e : existing) {
                if (e.getName().length() == PREFIX.length() + 1 && e.getName().startsWith(PREFIX)) {
                    EMOJI.put(e.getName().charAt(PREFIX.length()), e.getFormatted());
                }
            }
            for (char d = '0'; d <= '9'; d++) {
                if (EMOJI.containsKey(d)) continue;
                try (InputStream in = GreenDigits.class.getResourceAsStream("/digits/" + d + ".png")) {
                    if (in == null) throw new IllegalStateException("нет файла digits/" + d + ".png");
                    ApplicationEmoji created = jda.createApplicationEmoji(PREFIX + d, Icon.from(in, Icon.IconType.PNG)).complete();
                    EMOJI.put(d, created.getFormatted());
                }
            }
        } catch (Exception e) {
            System.err.println("Не удалось подготовить зелёные цифры: " + e.getMessage());
        }
    }

    /** Number written with green digit emojis, or plain number if emojis are unavailable. */
    public static String format(int number) {
        String s = Integer.toString(number);
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            String e = EMOJI.get(c);
            if (e == null) return s;
            sb.append(e);
        }
        return sb.toString();
    }
}
