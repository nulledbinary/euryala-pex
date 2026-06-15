package gg.euryalus.pex.prefix;

import gg.euryalus.item.ItemBuilder;
import gg.euryalus.menu.Button;
import gg.euryalus.menu.Menu;
import gg.euryalus.scheduler.Schedulers;
import gg.euryalus.text.Text;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Step 1 of {@code /prefix}: the fancy identity editor for one player. Shows a live preview of how the
 * target's name renders (prefix + name + suffix) and offers set/clear for the personal prefix and
 * suffix overrides, plus an entry into the {@link PermissionPickerMenu permission picker}.
 *
 * <p>Text entry uses the same Folia-safe one-shot chat prompt the grant flow uses
 * ({@link TextInputPrompt}); all writes go through {@link PrefixSession}, which re-validates and
 * persists, so the tab list and chat refresh on their own.</p>
 */
public final class PrefixEditorMenu extends Menu {

    /** Upper bound on a prefix/suffix string, so a personal override can't blow out the tab/chat line. */
    private static final int MAX_META_LENGTH = 48;

    private static final int SLOT_PREVIEW = 4;
    private static final int SLOT_SET_PREFIX = 10;
    private static final int SLOT_CLEAR_PREFIX = 11;
    private static final int SLOT_SET_SUFFIX = 13;
    private static final int SLOT_CLEAR_SUFFIX = 14;
    private static final int SLOT_PERMISSIONS = 16;
    private static final int SLOT_CLOSE = 22;

    private final PrefixSession session;
    private final Material filler;

    public PrefixEditorMenu(@NotNull PrefixSession session, @NotNull Material filler) {
        super("<dark_gray>Editing <gray>" + session.targetName(), 3);
        this.session = session;
        this.filler = filler;
    }

    @Override
    protected void build(@NotNull Player viewer) {
        // The editor operates on the target's live cached user; if they logged off, there's nothing to
        // edit safely. Offer a clean exit rather than acting on stale state.
        if (this.session.targetUser() == null) {
            setButton(SLOT_PREVIEW, Button.of(ItemBuilder.of(Material.BARRIER)
                    .name("<red>" + this.session.targetName() + " is offline")
                    .lore("<gray>Re-open <white>/prefix<gray> when they're online,",
                            "<gray>or use <white>/pex user<gray> for offline edits.")
                    .build()));
            setButton(SLOT_CLOSE, closeButton());
            fill(fillerItem());
            return;
        }

        setButton(SLOT_PREVIEW, Button.of(ItemBuilder.of(Material.NAME_TAG)
                .name(composeName())
                .lore(previewLore())
                .build()));

        setButton(SLOT_SET_PREFIX, Button.of(ItemBuilder.of(Material.NAME_TAG)
                        .name("<aqua>Set prefix")
                        .lore("<gray>Give this player a personal prefix",
                                "<gray>that overrides their rank's.",
                                "", "<yellow>Click to type a new prefix")
                        .build(),
                click -> promptMeta(click.player(), true)));

        setButton(SLOT_CLEAR_PREFIX, Button.of(ItemBuilder.of(Material.BARRIER)
                        .name("<red>Clear prefix")
                        .lore("<gray>Remove the personal prefix override.",
                                "<dark_gray>(falls back to the rank prefix)",
                                "", "<yellow>Click to clear")
                        .build(),
                click -> clearMeta(click.player(), true)));

        setButton(SLOT_SET_SUFFIX, Button.of(ItemBuilder.of(Material.NAME_TAG)
                        .name("<aqua>Set suffix")
                        .lore("<gray>Give this player a personal suffix",
                                "<gray>that overrides their rank's.",
                                "", "<yellow>Click to type a new suffix")
                        .build(),
                click -> promptMeta(click.player(), false)));

        setButton(SLOT_CLEAR_SUFFIX, Button.of(ItemBuilder.of(Material.BARRIER)
                        .name("<red>Clear suffix")
                        .lore("<gray>Remove the personal suffix override.",
                                "<dark_gray>(falls back to the rank suffix)",
                                "", "<yellow>Click to clear")
                        .build(),
                click -> clearMeta(click.player(), false)));

        setButton(SLOT_PERMISSIONS, Button.of(ItemBuilder.of(Material.COMPARATOR)
                        .name("<gold>Permissions")
                        .lore("<gray>Grant or revoke individual permission",
                                "<gray>nodes for this player.",
                                "", "<yellow>Click to open the picker")
                        .build(),
                click -> new PermissionPickerMenu(this.session, this.filler, null, 0).open(click.player())));

        setButton(SLOT_CLOSE, closeButton());
        fill(fillerItem());
    }

    // ---- prefix / suffix editing ------------------------------------------------

    private void promptMeta(Player player, boolean prefix) {
        player.closeInventory();
        String what = prefix ? "prefix" : "suffix";
        new TextInputPrompt(player,
                "<gold>Type a new " + what + " for <white>" + this.session.targetName()
                        + "<gold> using <white>&<gold> colour codes (e.g. <white>&b[VIP]<gold>), "
                        + "or <red>cancel<gold>.",
                input -> applyMeta(player, input, prefix),
                () -> reopen(player))
                .start();
    }

    /** Runs on the main thread (from the chat-prompt handler). Validates, then writes via the session. */
    private void applyMeta(Player player, String input, boolean prefix) {
        String what = prefix ? "prefix" : "suffix";
        if (input.isBlank()) {
            player.sendMessage(Text.mini("<red>Nothing entered. To remove the " + what
                    + ", use the <white>Clear<red> button."));
            reopen(player);
            return;
        }
        if (input.length() > MAX_META_LENGTH) {
            player.sendMessage(Text.mini("<red>That " + what + " is too long (max <white>"
                    + MAX_META_LENGTH + "<red> characters)."));
            reopen(player);
            return;
        }
        Runnable applied = () -> {
            player.sendMessage(Text.mini("<green>Set " + what + " for <white>"
                    + this.session.targetName() + "<green>: ").append(Text.legacy(input)));
            reopen(player);
        };
        if (prefix) {
            this.session.setPrefix(input, applied);
        } else {
            this.session.setSuffix(input, applied);
        }
    }

    /** Clear runs straight from a menu click (the viewer's region thread), so it can refresh in place. */
    private void clearMeta(Player player, boolean prefix) {
        String what = prefix ? "prefix" : "suffix";
        Runnable applied = () -> {
            player.sendMessage(Text.mini("<green>Cleared the " + what + " override for <white>"
                    + this.session.targetName() + "<green>."));
            refresh();
        };
        if (prefix) {
            this.session.setPrefix(null, applied);
        } else {
            this.session.setSuffix(null, applied);
        }
    }

    private void reopen(Player player) {
        // The chat-prompt handler runs on the global thread; opening a player's inventory must happen on
        // their own region thread (Folia), so hop there.
        Schedulers.entity(player).run(() -> new PrefixEditorMenu(this.session, this.filler).open(player));
    }

    // ---- presentation -----------------------------------------------------------

    /** The composed, coloured "[prefix ]name[suffix]" preview, mirroring how chat/tab will render it. */
    private Component composeName() {
        Component out = Component.empty();
        String prefix = this.session.effectivePrefix();
        String suffix = this.session.effectiveSuffix();
        if (prefix != null && !prefix.isEmpty()) {
            out = out.append(Text.legacy(prefix)).append(Component.space());
        }
        out = out.append(Component.text(this.session.targetName(), NamedTextColor.WHITE));
        if (suffix != null && !suffix.isEmpty()) {
            out = out.append(Text.legacy(suffix));
        }
        return out.decoration(TextDecoration.ITALIC, false);
    }

    private List<Component> previewLore() {
        List<Component> lore = new ArrayList<>();
        lore.add(metaLine("Prefix", this.session.prefixOverride()));
        lore.add(metaLine("Suffix", this.session.suffixOverride()));
        return lore;
    }

    /** A lore line showing a personal override as plain text (so {@code &} codes read literally), or
     *  a "(none)" note when the target inherits the rank's. Built as a Component to avoid running the
     *  stored override string through any markup parser. */
    private static Component metaLine(String label, @Nullable String override) {
        Component line = Component.text(label + " override: ", NamedTextColor.GRAY);
        if (override == null || override.isEmpty()) {
            line = line.append(Component.text("(none — uses rank)", NamedTextColor.DARK_GRAY));
        } else {
            line = line.append(Component.text(override, NamedTextColor.WHITE));
        }
        return line.decoration(TextDecoration.ITALIC, false);
    }

    private Button closeButton() {
        return Button.of(ItemBuilder.of(Material.BARRIER).name("<red>Close").build(),
                click -> click.close());
    }

    private org.bukkit.inventory.ItemStack fillerItem() {
        return ItemBuilder.of(this.filler).name("<reset>").build();
    }
}
