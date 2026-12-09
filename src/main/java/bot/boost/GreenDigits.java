package bot.boost;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Icon;
import net.dv8tion.jda.api.entities.emoji.ApplicationEmoji;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Discord can't color text inside an embed, so a green number is shown as one emoji image.
 * The image is assembled from bundled digit PNGs (no fonts needed) and uploaded as the bot's
 * own emoji "boost_n<number>" the first time that number is needed.
 */
public final class GreenDigits {

    private static final String PREFIX = "boost_v2n"; // bump version when the image look changes
    private static final int SIZE = 128;
    // Digit height and position inside the emoji box, tuned so it matches the "/14" heading text
    private static final int DIGIT_HEIGHT = 72;
    private static final int DIGIT_BOTTOM = 103;
    private static final int GAP = 5;

    private static final Map<Integer, String> EMOJI = new ConcurrentHashMap<>();
    private static final BufferedImage[] DIGITS = new BufferedImage[10];
    private static volatile JDA jda;

    private GreenDigits() {}

    public static void init(JDA api) {
        jda = api;
        try {
            for (int d = 0; d <= 9; d++) {
                try (InputStream in = GreenDigits.class.getResourceAsStream("/digits/" + d + ".png")) {
                    if (in == null) throw new IllegalStateException("нет файла digits/" + d + ".png");
                    DIGITS[d] = ImageIO.read(in);
                }
            }
            List<ApplicationEmoji> existing = api.retrieveApplicationEmojis().complete();
            for (ApplicationEmoji e : existing) {
                String name = e.getName();
                if (name.startsWith(PREFIX)) {
                    try {
                        EMOJI.put(Integer.parseInt(name.substring(PREFIX.length())), e.getFormatted());
                    } catch (NumberFormatException ignored) { }
                } else if (name.startsWith("boost_")) {
                    e.delete().queue(null, err -> { }); // emojis from previous versions
                }
            }
        } catch (Exception e) {
            System.err.println("Не удалось подготовить зелёные цифры: " + e.getMessage());
        }
    }

    /** Green emoji for the number, or the plain number if it can't be made. */
    public static String format(int number) {
        String cached = EMOJI.get(number);
        if (cached != null) return cached;
        if (jda == null || number < 0 || DIGITS[0] == null) return String.valueOf(number);
        try {
            ApplicationEmoji created = jda.createApplicationEmoji(PREFIX + number,
                    Icon.from(render(number), Icon.IconType.PNG)).complete();
            EMOJI.put(number, created.getFormatted());
            return created.getFormatted();
        } catch (Exception e) {
            System.err.println("Не удалось создать зелёное число " + number + ": " + e.getMessage());
            return String.valueOf(number);
        }
    }

    private static byte[] render(int number) throws Exception {
        String s = Integer.toString(number);
        int maxH = 0;
        for (char c : s.toCharArray()) maxH = Math.max(maxH, DIGITS[c - '0'].getHeight());
        double scale = (double) DIGIT_HEIGHT / maxH;
        double width = GAP * (s.length() - 1);
        for (char c : s.toCharArray()) width += DIGITS[c - '0'].getWidth() * scale;
        // Long numbers: shrink to fit the emoji box
        if (width > SIZE - 4) {
            double k = (SIZE - 4) / width;
            scale *= k;
            width *= k;
        }

        BufferedImage img = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        double x = (SIZE - width) / 2.0;
        for (char c : s.toCharArray()) {
            BufferedImage d = DIGITS[c - '0'];
            int w = (int) Math.round(d.getWidth() * scale);
            int h = (int) Math.round(d.getHeight() * scale);
            g.drawImage(d, (int) Math.round(x), DIGIT_BOTTOM - h, w, h, null);
            x += w + GAP * (scale / ((double) DIGIT_HEIGHT / maxH));
        }
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
