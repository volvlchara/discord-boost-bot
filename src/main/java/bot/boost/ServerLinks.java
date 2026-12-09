package bot.boost;

import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;

import java.util.List;

/** Link buttons shown under the boost message. */
public final class ServerLinks {

    private static final List<Button> BUTTONS = List.of(
            Button.link("https://discord.gg/logovovolvlchara", "LGV"),
            Button.link("https://discord.gg/morettiseattle", "More")
    );

    private ServerLinks() {}

    public static List<ActionRow> rows() {
        return List.of(ActionRow.of(BUTTONS));
    }
}
