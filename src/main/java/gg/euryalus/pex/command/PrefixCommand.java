package gg.euryalus.pex.command;

import gg.euryalus.command.CommandContext;
import gg.euryalus.command.CommandSpec;
import gg.euryalus.config.ConfigFile;
import gg.euryalus.pex.EuryalusPex;
import gg.euryalus.pex.model.Group;
import gg.euryalus.pex.model.User;
import gg.euryalus.pex.prefix.NodeCatalog;
import gg.euryalus.pex.prefix.PrefixEditorMenu;
import gg.euryalus.pex.prefix.PrefixSession;
import gg.euryalus.text.Text;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * The {@code /prefix <player>} entry point: opens the F4 identity editor (prefix/suffix + permission
 * picker) for a player, or — given extra arguments — fast-sets a prefix from the command line with
 * tab-completion of existing prefixes.
 *
 * <p>Gated behind {@link PrefixSession#PERMISSION}, so it is hidden from anyone who can't use it. Like
 * {@link GrantCommand}, this class only <em>opens</em> the GUI / hands off to the session; the editor's
 * writes are all re-validated inside {@link PrefixSession}, never here.</p>
 *
 * <p><b>Online targets only.</b> The editor is a live tool (it previews the rendered name and toggles
 * permissions on the cached user), so it requires the target online; offline edits remain available via
 * {@code /pex user}.</p>
 */
public final class PrefixCommand {

    /** Default filler if {@code prefix-editor.filler} is unset or unrecognised — matches the grant GUIs. */
    private static final Material DEFAULT_FILLER = Material.GRAY_STAINED_GLASS_PANE;
    /** Upper bound on a command-line prefix, matching the editor's limit. */
    private static final int MAX_PREFIX_LENGTH = 48;

    private PrefixCommand() {
    }

    /**
     * Registers {@code /prefix}, reading its presentation/safety config (filler material, protected-node
     * denylist, description overrides) once, here.
     *
     * @param plugin the owning plugin
     * @param config the plugin config (the {@code prefix-editor} section)
     */
    public static void register(@NotNull EuryalusPex plugin, @NotNull ConfigFile config) {
        NodeCatalog catalog = new NodeCatalog(config);
        Material filler = parseFiller(config.getString("prefix-editor.filler", DEFAULT_FILLER.name()), plugin);

        plugin.commands().register(CommandSpec.create("prefix")
                .description("Edit a player's prefix, suffix and permissions via a GUI")
                .permission(PrefixSession.PERMISSION)
                .handler(c -> open(plugin, catalog, filler, c))
                .completer((sender, args) -> complete(plugin, args))
                .build());
    }

    private static void open(EuryalusPex plugin, NodeCatalog catalog, Material filler, CommandContext c) {
        // Non-players are rejected with a clean message via CommandException — the GUI needs a viewer.
        Player editor = c.player();
        if (c.args().length < 1) {
            c.reply("<red>Usage: <white>/prefix <player> [prefix…]");
            return;
        }
        String name = c.args()[0];
        Player target = Bukkit.getPlayerExact(name);
        if (target == null) {
            c.reply("<red><p> must be online to use <white>/prefix<red> — use <white>/pex user <p> prefix "
                    + "<red>for offline edits.", Text.placeholder("p", name));
            return;
        }

        PrefixSession session = new PrefixSession(plugin.manager(), catalog, editor,
                target.getUniqueId(), target.getName());

        // Fast path: `/prefix <player> <prefix…>` sets the prefix directly (tab-completed from existing
        // prefixes). With just the player name, open the full editor instead.
        if (c.args().length >= 2) {
            String value = c.joinArgs(1);
            if (value.length() > MAX_PREFIX_LENGTH) {
                c.reply("<red>That prefix is too long (max <white><n><red> characters).",
                        Text.placeholder("n", MAX_PREFIX_LENGTH));
                return;
            }
            // Build the confirmation as a Component: `value` is an admin-typed legacy string and must
            // never be concatenated into a MiniMessage string (a stray '<' would break parsing).
            session.setPrefix(value, () -> c.reply(Text.mini("<green>Set prefix for <white>"
                    + target.getName() + "<green>: ").append(Text.legacy(value))));
            return;
        }

        new PrefixEditorMenu(session, filler).open(editor);
    }

    // ---- tab completion ---------------------------------------------------------

    private static List<String> complete(EuryalusPex plugin, String[] args) {
        if (args.length <= 1) {
            return PexCommands.onlinePlayers();
        }
        // The "tab-completion of existing prefixes" deliverable: offer single-token prefixes already in
        // use (across groups and online users) for the first prefix argument. Multi-word prefixes are
        // better set via the GUI, so we don't try to complete those.
        if (args.length == 2) {
            return existingPrefixes(plugin);
        }
        return List.of();
    }

    /** Distinct, single-token, non-blank prefixes currently in use by groups or online users, sorted. */
    private static List<String> existingPrefixes(EuryalusPex plugin) {
        TreeSet<String> prefixes = new TreeSet<>();
        for (Group group : plugin.manager().groups()) {
            addIfToken(prefixes, group.prefix());
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            User user = plugin.manager().cachedUser(player.getUniqueId());
            if (user != null) {
                addIfToken(prefixes, user.prefix());
            }
        }
        return new ArrayList<>(prefixes);
    }

    private static void addIfToken(TreeSet<String> out, String prefix) {
        if (prefix != null && !prefix.isBlank() && !prefix.contains(" ")) {
            out.add(prefix);
        }
    }

    private static Material parseFiller(String name, EuryalusPex plugin) {
        Material material = Material.matchMaterial(name);
        if (material == null || !material.isItem()) {
            plugin.getSLF4JLogger().warn("prefix-editor.filler '{}' is not a valid item material — "
                    + "falling back to {}.", name, DEFAULT_FILLER.name());
            return DEFAULT_FILLER;
        }
        return material;
    }
}
