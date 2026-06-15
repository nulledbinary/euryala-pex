package gg.euryalus.pex.display;

import gg.euryalus.pex.permission.AttachmentService;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

/**
 * F6 — tab list prefix/suffix. Sets each player's tab-list name to their shared {@link DisplayNames}
 * component (the same one chat uses, minus the trailing {@code ": "}), so the tab shows the
 * rank-prefixed, coloured name.
 *
 * <p>It hangs off {@link AttachmentService#onApply(java.util.function.Consumer)} rather than a
 * polling task: that seam already fires on the player's region thread after a permission apply —
 * on join and on every rank change — which is exactly when the tab name needs refreshing, and is
 * the only thread on which mutating the player (Folia) is safe.</p>
 */
public final class TabListUpdater {

    private final DisplayNames displayNames;

    public TabListUpdater(@NotNull DisplayNames displayNames) {
        this.displayNames = displayNames;
    }

    /**
     * Registers the tab updater on the attachment service's post-apply seam. Only call this when
     * {@code options.format-tab} is enabled.
     *
     * @param attachments the attachment service whose apply seam drives the refresh
     */
    public void register(@NotNull AttachmentService attachments) {
        attachments.onApply(this::update);
    }

    /** Refreshes one player's tab-list name. Runs on the player's region thread (via the seam). */
    private void update(@NotNull Player player) {
        Component name = this.displayNames.displayName(player);
        player.playerListName(name);
    }
}
