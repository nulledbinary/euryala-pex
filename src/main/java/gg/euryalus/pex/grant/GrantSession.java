package gg.euryalus.pex.grant;

import gg.euryalus.pex.model.Group;
import gg.euryalus.pex.model.User;
import gg.euryalus.pex.permission.PermissionManager;
import gg.euryalus.text.Text;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * The context that flows through the {@code /grant} GUI (rank-select → duration-select → apply).
 *
 * <p>This class owns the <b>authoritative re-validation</b> for a grant. The GUI is untrusted: a
 * malicious client can fabricate clicks on slots that were never rendered, re-open a stale menu
 * after losing permission, or race the target going offline. So nothing in the menus is trusted —
 * every apply funnels through {@link #attemptGrant}, which re-derives the granter's live authority,
 * re-resolves the target, and re-checks the escalation guard against the actual chosen rank before
 * any privilege is written. The menus only ever <em>display</em>; this is where the decision is made.</p>
 */
public final class GrantSession {

    /** Permission gating {@code /grant} and the GUI. Also added to the {@code admin} ladder tier. */
    public static final String PERMISSION = "euryaluspex.grant";

    private final PermissionManager manager;
    private final Player granter;
    private final UUID targetUuid;
    private final String targetName;

    /**
     * @param manager    the live permission manager
     * @param granter    the player driving the GUI
     * @param targetUuid the player being granted to
     * @param targetName best-known target name (for messages and the offline-edit path)
     */
    public GrantSession(@NotNull PermissionManager manager, @NotNull Player granter,
                        @NotNull UUID targetUuid, @NotNull String targetName) {
        this.manager = manager;
        this.granter = granter;
        this.targetUuid = targetUuid;
        this.targetName = targetName;
    }

    @NotNull
    public PermissionManager manager() {
        return this.manager;
    }

    @NotNull
    public Player granter() {
        return this.granter;
    }

    @NotNull
    public UUID targetUuid() {
        return this.targetUuid;
    }

    @NotNull
    public String targetName() {
        return this.targetName;
    }

    /**
     * Resolves the granter's CURRENT grant authority from the live model. Console is not represented
     * here (only players drive the GUI); a player who somehow holds {@code *} is detected via the
     * resolved-permission map and granted the wildcard bypass. Recomputed on every call so a granter
     * who was demoted mid-flow immediately loses reach.
     *
     * @return the granter's authority, or {@code null} if their user isn't loaded (treat as no reach)
     */
    @Nullable
    public PermissionManager.GrantAuthority authority() {
        User granterUser = this.manager.cachedUser(this.granter.getUniqueId());
        if (granterUser == null) {
            return null;
        }
        return this.manager.authorityOf(granterUser);
    }

    /**
     * @return the ranks this granter may currently grant, heaviest first; empty if they have no
     *         reach (e.g. user not loaded). Recomputed live, so the menu can't show a stale set.
     */
    @NotNull
    public List<Group> grantableRanks() {
        PermissionManager.GrantAuthority authority = authority();
        if (authority == null) {
            return List.of();
        }
        return this.manager.grantableRanks(authority.ceiling(), authority.wildcard());
    }

    /** The outcome of an apply attempt, for the menu to message and react to. */
    public record Outcome(boolean ok, @NotNull String message) {
    }

    /**
     * Re-validates and, if permitted, applies a grant of {@code rankName} for {@code durationMillis}
     * ({@code 0} = permanent). This is the ONLY path that writes privilege from the GUI.
     *
     * <p>Checks, in order, all against the LIVE model (never the click):</p>
     * <ol>
     *   <li>the granter still holds {@link #PERMISSION} (could have been revoked mid-flow);</li>
     *   <li>the granter still has resolvable authority;</li>
     *   <li>the rank still exists;</li>
     *   <li>the escalation guard: the rank's weight is strictly below the granter's ceiling, unless
     *       the granter holds {@code *}. This is the anti-privilege-escalation guard and is enforced
     *       here regardless of what the menu showed.</li>
     * </ol>
     *
     * On success the grant is applied via {@link PermissionManager#grantRank} (one atomic user write
     * + recalc) and {@code onApplied} runs on the main thread.
     *
     * @param rankName       the chosen rank (case-insensitive)
     * @param durationMillis the grant duration in ms, or {@code 0} for permanent
     * @param onApplied      run on the main thread once the grant is persisted (e.g. to close the GUI)
     * @return an {@link Outcome}; on failure {@code onApplied} is NOT run and nothing is written
     */
    @NotNull
    public Outcome attemptGrant(@NotNull String rankName, long durationMillis, @NotNull Runnable onApplied) {
        if (!this.granter.hasPermission(PERMISSION)) {
            return new Outcome(false, "You no longer have permission to grant ranks.");
        }
        PermissionManager.GrantAuthority authority = authority();
        if (authority == null) {
            return new Outcome(false, "Your permission data isn't loaded — try again.");
        }
        Group rank = this.manager.group(rankName);
        if (rank == null) {
            return new Outcome(false, "That rank no longer exists.");
        }
        // The escalation guard — re-checked here, never trusted from the menu/click/slot.
        if (!this.manager.canGrant(authority.ceiling(), authority.wildcard(), rank)) {
            return new Outcome(false, "You can't grant a rank equal to or above your own.");
        }
        long expiry = Durations.expiryAt(System.currentTimeMillis(), durationMillis);
        this.manager.grantRank(this.targetUuid, this.targetName, rank.name(), expiry,
                this.granter.getUniqueId(), onApplied);

        String label = durationMillis <= 0L ? "permanently" : "for " + Durations.describe(durationMillis);
        return new Outcome(true, "Granted " + Text.plain(rankDisplay(rank)) + " to "
                + this.targetName + " " + label + ".");
    }

    /** @return a display component for a rank: its prefix if set, else its name. */
    @NotNull
    public static net.kyori.adventure.text.Component rankDisplay(@NotNull Group rank) {
        if (rank.prefix() != null && !rank.prefix().isBlank()) {
            return Text.legacy(rank.prefix());
        }
        return Text.mini("<white>" + rank.name());
    }
}
