package gg.euryalus.pex.prefix;

import gg.euryalus.pex.model.Node;
import gg.euryalus.pex.model.User;
import gg.euryalus.pex.permission.PermissionManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The context that flows through the {@code /prefix} editor (prefix/suffix editing and the permission
 * picker) and, crucially, owns the <b>authoritative re-validation</b> for every privileged write.
 *
 * <p>Exactly like {@link gg.euryalus.pex.grant.GrantSession}, the menus are untrusted: a client can
 * fabricate a click on a node slot that was never rendered, re-open a stale menu after losing
 * permission, or race the target offline. So nothing the menu shows is trusted — every prefix/suffix
 * write and every node toggle funnels through this class, which re-derives the editor's live authority
 * and re-checks the guard against the actual model before anything is written.</p>
 *
 * <h2>Node-grant guard ({@link #attemptToggleNode})</h2>
 * A node toggle is permitted only if, re-checked live on every click:
 * <ol>
 *   <li>the editor still holds {@link #PERMISSION} (could have been revoked mid-flow);</li>
 *   <li>the editor's user is loaded (authority resolvable);</li>
 *   <li>the target is still online (the picker edits the live cached user — see the class note);</li>
 *   <li>the node is {@linkplain NodeCatalog#isGrantableShape grantable in shape} — concrete (never a
 *       wildcard) and not on the protected denylist;</li>
 *   <li><b>can't give what you don't have</b>: the editor effectively holds the node themselves (or
 *       holds {@code *}). This makes {@code /prefix} strictly safer than {@code /pex user permission},
 *       which has no per-node escalation guard at all.</li>
 * </ol>
 *
 * <p><b>Online-only.</b> The picker toggles a node on the target's <em>cached</em> user and reflects
 * the change immediately, so it requires the target to be online; the command refuses to open the GUI
 * otherwise. Offline permission edits remain available through {@code /pex user permission}. Prefix and
 * suffix writes go through {@link PermissionManager#editUser}, which itself handles online and offline,
 * but the GUI is gated to online targets for one coherent, race-free model.</p>
 */
public final class PrefixSession {

    /**
     * Permission gating {@code /prefix} and its GUIs. Set to the existing admin node so the same staff
     * who can already run {@code /pex} get the friendlier (and, thanks to the guard above, safer) tool
     * out of the box, with no ladder re-seed needed on upgrade.
     */
    public static final String PERMISSION = "euryaluspex.admin";

    /** How a node currently resolves for the target — drives the picker's label and toggle direction. */
    public enum NodeState {
        /** A positive node set directly on the user; clicking revokes it. */
        GRANTED_DIRECT,
        /** A negative node set directly on the user; clicking replaces it with a grant. */
        DENIED_DIRECT,
        /** Granted via an inherited rank/group (no personal node); clicking pins a personal grant. */
        INHERITED_TRUE,
        /** Explicitly denied via an inherited rank/group; clicking pins a personal grant. */
        INHERITED_FALSE,
        /** Not set anywhere; clicking grants it personally. */
        UNSET
    }

    /** The outcome of a write attempt, for the menu to message and react to. */
    public record Outcome(boolean ok, @NotNull String message) {
    }

    private final PermissionManager manager;
    private final NodeCatalog catalog;
    private final org.bukkit.entity.Player editor;
    private final UUID targetUuid;
    private final String targetName;

    public PrefixSession(@NotNull PermissionManager manager, @NotNull NodeCatalog catalog,
                         @NotNull org.bukkit.entity.Player editor, @NotNull UUID targetUuid,
                         @NotNull String targetName) {
        this.manager = manager;
        this.catalog = catalog;
        this.editor = editor;
        this.targetUuid = targetUuid;
        this.targetName = targetName;
    }

    @NotNull
    public NodeCatalog catalog() {
        return this.catalog;
    }

    @NotNull
    public String targetName() {
        return this.targetName;
    }

    @NotNull
    public UUID targetUuid() {
        return this.targetUuid;
    }

    /** @return the target's live cached user, or {@code null} if they are not (or no longer) online. */
    @Nullable
    public User targetUser() {
        return this.manager.cachedUser(this.targetUuid);
    }

    // ---- prefix / suffix --------------------------------------------------------

    /**
     * Sets (or clears, with {@code null}) the target's personal prefix override and persists it.
     * Display refresh is automatic: {@link PermissionManager#editUser} recalculates the online target,
     * whose post-apply seam refreshes the tab list, and chat re-reads the prefix per message.
     */
    public void setPrefix(@Nullable String value, @NotNull Runnable onApplied) {
        this.manager.editUser(this.targetUuid, this.targetName, u -> u.prefix(value), onApplied);
    }

    /** Sets (or clears, with {@code null}) the target's personal suffix override and persists it. */
    public void setSuffix(@Nullable String value, @NotNull Runnable onApplied) {
        this.manager.editUser(this.targetUuid, this.targetName, u -> u.suffix(value), onApplied);
    }

    /** @return the target's personal prefix override, or {@code null} if they inherit their rank's. */
    @Nullable
    public String prefixOverride() {
        User user = targetUser();
        return user == null ? null : user.prefix();
    }

    /** @return the target's personal suffix override, or {@code null} if they inherit their rank's. */
    @Nullable
    public String suffixOverride() {
        User user = targetUser();
        return user == null ? null : user.suffix();
    }

    /** @return the prefix the target effectively shows (override, else rank), or {@code null}. */
    @Nullable
    public String effectivePrefix() {
        User user = targetUser();
        return user == null ? null : this.manager.prefix(user, null);
    }

    /** @return the suffix the target effectively shows (override, else rank), or {@code null}. */
    @Nullable
    public String effectiveSuffix() {
        User user = targetUser();
        return user == null ? null : this.manager.suffix(user, null);
    }

    // ---- permission picker ------------------------------------------------------

    /**
     * @param filter optional case-insensitive substring filter on the node name; {@code null}/blank for all
     * @return the nodes this editor may currently hand out — the candidate universe narrowed to nodes the
     *         editor effectively holds (or all, if they hold {@code *}) — sorted, ready for the picker.
     *         Display only; the actual write is re-validated in {@link #attemptToggleNode}.
     */
    @NotNull
    public List<String> grantableNodes(@Nullable String filter) {
        User granterUser = this.manager.cachedUser(this.editor.getUniqueId());
        if (granterUser == null) {
            return List.of();
        }
        Map<String, Boolean> resolved = this.manager.resolve(granterUser, null);
        boolean wildcard = Boolean.TRUE.equals(resolved.get("*"));
        String f = filter == null ? "" : filter.toLowerCase(Locale.ROOT).trim();

        List<String> out = new ArrayList<>();
        for (String node : this.catalog.candidateNodes()) {
            if (!f.isEmpty() && !node.contains(f)) {
                continue;
            }
            if (wildcard || Boolean.TRUE.equals(PermissionManager.check(resolved, node))) {
                out.add(node);
            }
        }
        return out;
    }

    /**
     * @param node a permission node (case-insensitive)
     * @return how the node currently resolves for the target, for the picker's label/icon. {@link
     *         NodeState#UNSET} if the target isn't loaded.
     */
    @NotNull
    public NodeState nodeState(@NotNull String node) {
        String n = node.toLowerCase(Locale.ROOT);
        User user = targetUser();
        if (user == null) {
            return NodeState.UNSET;
        }
        Node direct = directNode(user, n);
        if (direct != null) {
            return direct.value() ? NodeState.GRANTED_DIRECT : NodeState.DENIED_DIRECT;
        }
        Boolean inherited = PermissionManager.check(this.manager.resolve(user, null), n);
        if (Boolean.TRUE.equals(inherited)) {
            return NodeState.INHERITED_TRUE;
        }
        if (Boolean.FALSE.equals(inherited)) {
            return NodeState.INHERITED_FALSE;
        }
        return NodeState.UNSET;
    }

    /**
     * Re-validates and, if permitted, toggles {@code node} on the target: if the target already has a
     * <em>personal</em> grant of it, that personal node is removed (revoke); otherwise a permanent,
     * global personal grant is added (granting, and overriding any personal deny). This is the ONLY path
     * that writes a permission from the picker, and it trusts nothing the menu rendered.
     *
     * @param rawNode   the clicked node
     * @param onApplied run on the main thread once the write is persisted (e.g. to refresh the menu)
     * @return an {@link Outcome}; on failure {@code onApplied} is NOT run and nothing is written
     */
    @NotNull
    public Outcome attemptToggleNode(@NotNull String rawNode, @NotNull Runnable onApplied) {
        String node = rawNode.toLowerCase(Locale.ROOT);
        if (!this.editor.hasPermission(PERMISSION)) {
            return new Outcome(false, "You no longer have permission to edit permissions.");
        }
        User granterUser = this.manager.cachedUser(this.editor.getUniqueId());
        if (granterUser == null) {
            return new Outcome(false, "Your permission data isn't loaded — try again.");
        }
        User targetUser = this.manager.cachedUser(this.targetUuid);
        if (targetUser == null) {
            return new Outcome(false, this.targetName + " is no longer online.");
        }
        if (!this.catalog.isGrantableShape(node)) {
            return new Outcome(false, "That node can't be managed here (it's protected or a wildcard).");
        }
        // The escalation guard: you can only hand out a node you yourself effectively hold (check()
        // resolves wildcards and the universal *, so a legitimate wildcard holder passes). Re-checked
        // live here, never trusted from the rendered list.
        if (!Boolean.TRUE.equals(PermissionManager.check(this.manager.resolve(granterUser, null), node))) {
            return new Outcome(false, "You can't grant a node you don't hold yourself.");
        }

        Node direct = directNode(targetUser, node);
        boolean revoke = direct != null && direct.value();
        this.manager.editUser(this.targetUuid, this.targetName, u -> {
            if (revoke) {
                u.removeNode(node, null);
            } else {
                u.setNode(new Node(node, true, null, 0L));
            }
        }, onApplied);

        return revoke
                ? new Outcome(true, "Revoked " + node + " from " + this.targetName + ".")
                : new Outcome(true, "Granted " + node + " to " + this.targetName + ".");
    }

    /** Finds the target's own global node for {@code permission} (world == null), or {@code null}. */
    @Nullable
    private static Node directNode(@NotNull User user, @NotNull String permission) {
        for (Node node : user.nodes()) {
            if (node.permission().equals(permission) && node.world() == null) {
                return node;
            }
        }
        return null;
    }
}
