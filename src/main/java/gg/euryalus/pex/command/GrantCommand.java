package gg.euryalus.pex.command;

import gg.euryalus.command.CommandContext;
import gg.euryalus.command.CommandSpec;
import gg.euryalus.pex.EuryalusPex;
import gg.euryalus.pex.grant.GrantSession;
import gg.euryalus.pex.grant.RankSelectMenu;
import gg.euryalus.text.Text;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.List;

/**
 * The {@code /grant <player>} entry point: opens the F3 rank-grant GUI for a target. Gated behind
 * {@link GrantSession#PERMISSION} ({@code euryaluspex.grant}), so the command is hidden from anyone
 * who can't grant.
 *
 * <p>This class only <em>opens</em> the GUI; it grants nothing on its own authority. The granter's
 * reach is re-derived live and the escalation guard is enforced inside
 * {@link GrantSession#attemptGrant} — never here and never from a menu click — so being able to
 * reach this command is not, by itself, the right to grant any particular rank.</p>
 */
public final class GrantCommand {

    /** Decorative pane filling the empty slots of the grant menus. */
    private static final Material FILLER = Material.GRAY_STAINED_GLASS_PANE;

    private GrantCommand() {
    }

    public static void register(EuryalusPex plugin) {
        plugin.commands().register(CommandSpec.create("grant")
                .description("Grant a player a rank via a GUI, optionally for a limited time")
                .permission(GrantSession.PERMISSION)
                .handler(c -> open(plugin, c))
                .completer((sender, args) -> args.length <= 1 ? PexCommands.onlinePlayers() : List.of())
                .build());
    }

    private static void open(EuryalusPex plugin, CommandContext c) {
        // Non-players are rejected with a clean message via CommandException — the GUI needs a viewer.
        Player granter = c.player();
        if (c.args().length < 1) {
            c.reply("<red>Usage: <white>/grant <player>");
            return;
        }
        String name = c.args()[0];
        PexCommands.Target target = PexCommands.resolveTarget(name);
        if (target == null) {
            c.reply("<red>Player not found (never seen on this server): <white><p>",
                    Text.placeholder("p", name));
            return;
        }
        // The menu only ever displays grantable ranks; the actual write is re-validated in the session.
        GrantSession session = new GrantSession(plugin.manager(), granter, target.uuid(), target.name());
        new RankSelectMenu(session, FILLER).open(granter);
    }
}
