package gg.euryalus.pex.grant;

import gg.euryalus.item.ItemBuilder;
import gg.euryalus.menu.Button;
import gg.euryalus.menu.Menu;
import gg.euryalus.pex.model.Group;
import gg.euryalus.text.Text;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * Step 1 of {@code /grant}: pick the rank to grant. Lists the ranks the granter may currently grant
 * (heaviest first), each clickable; selecting one opens {@link DurationSelectMenu}.
 *
 * <p>Security: the displayed set comes from {@link GrantSession#grantableRanks()}, which is
 * re-derived from the live model on open — so a granter can only ever <em>see</em> ranks strictly
 * below their own. But display is not the guard: the actual grant is re-validated in
 * {@link GrantSession#attemptGrant} when a duration is chosen, so even a fabricated click on a rank
 * that was never rendered is rejected.</p>
 */
public final class RankSelectMenu extends Menu {

    private final GrantSession session;
    private final Material filler;

    public RankSelectMenu(@NotNull GrantSession session, @NotNull Material filler) {
        super("<dark_gray>Grant rank to <gray>" + session.targetName(), 6);
        this.session = session;
        this.filler = filler;
    }

    @Override
    protected void build(@NotNull Player viewer) {
        List<Group> ranks = this.session.grantableRanks();

        if (ranks.isEmpty()) {
            setButton(22, Button.of(ItemBuilder.of(Material.BARRIER)
                    .name("<red>No grantable ranks")
                    .lore("<gray>You have no ranks below your own to grant.")
                    .build()));
            fill(filler());
            return;
        }

        // Lay ranks out across the central rows (slots 10..) so they read top-to-bottom heaviest
        // first, skipping the bordered edges for a tidy chest layout.
        int[] slots = contentSlots(ranks.size());
        for (int i = 0; i < ranks.size() && i < slots.length; i++) {
            Group rank = ranks.get(i);
            setButton(slots[i], rankButton(rank));
        }
        fill(filler());
    }

    private Button rankButton(Group rank) {
        Component prefix = GrantSession.rankDisplay(rank);
        List<String> lore = new ArrayList<>();
        lore.add("<dark_gray>Weight <gray>" + rank.weight());
        lore.add("");
        lore.add("<yellow>Click to choose a duration");
        return Button.of(ItemBuilder.of(iconFor(rank))
                        .name(Text.item("<white>" + Text.plain(prefix)))
                        .lore(lore.toArray(new String[0]))
                        .build(),
                click -> new DurationSelectMenu(this.session, rank, this.filler).open(click.player()));
    }

    /** A loose, name-based icon so each rank reads distinctly without per-rank config. */
    private static Material iconFor(Group rank) {
        String name = rank.name();
        if (name.contains("owner")) {
            return Material.NETHER_STAR;
        }
        if (name.contains("admin")) {
            return Material.REDSTONE;
        }
        if (name.contains("mod")) {
            return Material.EMERALD;
        }
        return Material.PAPER;
    }

    private org.bukkit.inventory.ItemStack filler() {
        return ItemBuilder.of(this.filler).name("<reset>").build();
    }

    /** Central content slots for a 6-row chest, avoiding the border, enough for the staff ladder. */
    private static int[] contentSlots(int count) {
        int[] all = {
                10, 11, 12, 13, 14, 15, 16,
                19, 20, 21, 22, 23, 24, 25,
                28, 29, 30, 31, 32, 33, 34,
                37, 38, 39, 40, 41, 42, 43,
        };
        if (count >= all.length) {
            return all;
        }
        int[] out = new int[count];
        System.arraycopy(all, 0, out, 0, count);
        return out;
    }
}
