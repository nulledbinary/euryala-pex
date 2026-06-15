package gg.euryalus.pex.display;

import gg.euryalus.pex.model.User;
import gg.euryalus.pex.permission.PermissionManager;
import gg.euryalus.text.Text;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The single source of truth for a player's formatted display name, shared by chat (F5) and the
 * tab list (F6) so the two can never drift. Given a player, it resolves their rank prefix/suffix
 * from the F2 rank data (the {@link PermissionManager}) and composes a Hypixel-style component:
 * {@code [prefix ] name [suffix]}, with the name coloured by the rank colour.
 *
 * <p><b>Threading.</b> Meta is read from the manager's concurrent model with {@code world == null}
 * (group meta ignores world), so this is safe to call off the main/region thread — which the chat
 * renderer needs, since {@code AsyncChatEvent} fires async. Only the admin-controlled prefix/suffix
 * strings are parsed (via {@link Text#legacy(String)}); player input is never routed through here.</p>
 */
public final class DisplayNames {

    private final PermissionManager manager;

    public DisplayNames(@NotNull PermissionManager manager) {
        this.manager = manager;
    }

    /**
     * Builds the composed display-name component for {@code player}: prefix, name and suffix, with
     * conditional spacing. A default-rank player with neither prefix nor suffix renders as just the
     * name (no empty brackets, no stray spaces).
     *
     * @param player the player whose name to format
     * @return the display-name component (never {@code null})
     */
    @NotNull
    public Component displayName(@NotNull Player player) {
        String prefix = null;
        String suffix = null;

        // Resolve from the cached (online) user. If the user isn't cached yet — e.g. the join load
        // hasn't completed — we fall back to no prefix/suffix rather than blocking. world == null
        // because group meta ignores world; this keeps the read off-thread-safe (concurrent model).
        User user = this.manager.cachedUser(player.getUniqueId());
        if (user != null) {
            prefix = this.manager.prefix(user, null);
            suffix = this.manager.suffix(user, null);
        }

        boolean hasPrefix = prefix != null && !prefix.isEmpty();
        boolean hasSuffix = suffix != null && !suffix.isEmpty();

        // The name is coloured with the rank colour = the trailing legacy colour of the prefix.
        // With no prefix it defaults to white (a plain default-rank name).
        TextColor nameColor = hasPrefix ? trailingColor(prefix) : NamedTextColor.WHITE;
        Component name = Component.text(player.getName(), nameColor);

        Component out = Component.empty();
        if (hasPrefix) {
            // Admin-controlled string — safe to parse. Append a single trailing space before the name.
            out = out.append(Text.legacy(prefix)).append(Component.space());
        }
        out = out.append(name);
        if (hasSuffix) {
            // Admin-controlled string — safe to parse. No leading space (Hypixel style, e.g. name[suffix]).
            out = out.append(Text.legacy(suffix));
        }
        return out;
    }

    /**
     * Extracts the trailing legacy <em>colour</em> from an {@code &}-coded string, to colour the
     * name with the rank's colour. Scans left-to-right and keeps the last colour code seen, ignoring
     * formatting codes ({@code &l}, {@code &o}, …) and the reset code. For {@code "&4&lOWNER"} this
     * returns red ({@code &4}), not the bold format. Returns white if no colour code is present.
     *
     * @param legacy the {@code &}-coded prefix string
     * @return the trailing colour, or white if none
     */
    @NotNull
    static TextColor trailingColor(@NotNull String legacy) {
        TextColor color = NamedTextColor.WHITE;
        for (int i = 0; i + 1 < legacy.length(); i++) {
            char c = legacy.charAt(i);
            if (c != '&' && c != '§') {
                continue;
            }
            char code = Character.toLowerCase(legacy.charAt(i + 1));
            TextColor parsed = colorCode(code);
            if (parsed != null) {
                color = parsed; // keep the last colour seen; formats/reset don't change it
            }
            i++; // consume the code char
        }
        return color;
    }

    /**
     * Maps a single legacy colour code character (0-9, a-f) to its {@link NamedTextColor}. Returns
     * {@code null} for formatting codes (k-o), the reset code (r), and anything else — so callers can
     * distinguish "no colour change" from a real colour.
     */
    @Nullable
    private static TextColor colorCode(char code) {
        return switch (Character.toLowerCase(code)) {
            case '0' -> NamedTextColor.BLACK;
            case '1' -> NamedTextColor.DARK_BLUE;
            case '2' -> NamedTextColor.DARK_GREEN;
            case '3' -> NamedTextColor.DARK_AQUA;
            case '4' -> NamedTextColor.DARK_RED;
            case '5' -> NamedTextColor.DARK_PURPLE;
            case '6' -> NamedTextColor.GOLD;
            case '7' -> NamedTextColor.GRAY;
            case '8' -> NamedTextColor.DARK_GRAY;
            case '9' -> NamedTextColor.BLUE;
            case 'a' -> NamedTextColor.GREEN;
            case 'b' -> NamedTextColor.AQUA;
            case 'c' -> NamedTextColor.RED;
            case 'd' -> NamedTextColor.LIGHT_PURPLE;
            case 'e' -> NamedTextColor.YELLOW;
            case 'f' -> NamedTextColor.WHITE;
            default -> null; // k-o (formats), r (reset), or non-code
        };
    }
}
