package bot.boost;

import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;

import java.util.ArrayList;
import java.util.List;

/** Buttons under the boost message: page arrows (when needed) and server links. */
public final class ServerLinks {

    public static final String PREV_ID = "boost:prev";
    public static final String NEXT_ID = "boost:next";

    private ServerLinks() {}

    public static List<ActionRow> rows(int pages) {
        List<Button> buttons = new ArrayList<>();
        if (pages > 1) {
            buttons.add(Button.secondary(PREV_ID, Emoji.fromUnicode("◀")));
            buttons.add(Button.secondary(NEXT_ID, Emoji.fromUnicode("▶")));
        }
        buttons.add(Button.link("https://discord.gg/logovovolvlchara", "LGV"));
        buttons.add(Button.link("https://discord.gg/morettiseattle", "More"));
        return List.of(ActionRow.of(buttons));
    }
}
