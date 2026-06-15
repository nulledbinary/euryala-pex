package gg.euryalus.pex.permission;

import gg.euryalus.event.Events;
import gg.euryalus.plugin.AbstractModule;
import gg.euryalus.scheduler.Schedulers;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.jetbrains.annotations.NotNull;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The Bukkit half of the engine: loads a user's data on join, pushes their resolved permissions
 * onto a {@link PermissionAttachment} so {@code player.hasPermission(...)} — and therefore every
 * other plugin — sees them, and rebuilds that attachment whenever the model changes.
 *
 * <p>Wildcards are expanded against the server's registered permissions so {@code essentials.*}
 * or {@code *} actually grants the underlying nodes; explicit nodes are applied last and win over
 * any wildcard expansion. Recalculations are debounced by a configurable tick delay.</p>
 */
public final class AttachmentService extends AbstractModule implements PermissionRecalculator {

    private final PermissionManager manager;
    private final boolean applyAttachments;
    private final boolean expandWildcards;
    private final int recalculateDelayTicks;

    private final Map<UUID, PermissionAttachment> attachments = new HashMap<>();

    /**
     * Post-apply hooks, invoked at the end of {@link #applyNow(Player)} — i.e. on the player's
     * region thread, after their permissions have been recalculated. The display module (F6 tab
     * list) registers here so the tab name refreshes on join and on every rank change, with no
     * polling. Copy-on-write because registration happens on enable while invocation happens on
     * region threads.
     */
    private final CopyOnWriteArrayList<Consumer<Player>> applyHooks = new CopyOnWriteArrayList<>();

    public AttachmentService(@NotNull PermissionManager manager, boolean applyAttachments,
                             boolean expandWildcards, int recalculateDelayTicks) {
        this.manager = manager;
        this.applyAttachments = applyAttachments;
        this.expandWildcards = expandWildcards;
        this.recalculateDelayTicks = Math.max(0, recalculateDelayTicks);
    }

    @NotNull
    @Override
    public String name() {
        return "Attachments";
    }

    @Override
    public void onEnable() {
        Events.subscribe(PlayerJoinEvent.class)
                .handler(e -> {
                    Player player = e.getPlayer();
                    this.manager.loadOnlineUser(player.getUniqueId(), player.getName(),
                            user -> scheduleApply(player));
                })
                .bindWith(this);

        Events.subscribe(PlayerQuitEvent.class)
                .handler(e -> {
                    UUID id = e.getPlayer().getUniqueId();
                    removeAttachment(e.getPlayer());
                    this.manager.unloadUser(id);
                })
                .bindWith(this);

        // After a /reload, players are already online and won't fire PlayerJoinEvent.
        for (Player player : Bukkit.getOnlinePlayers()) {
            this.manager.loadOnlineUser(player.getUniqueId(), player.getName(),
                    user -> scheduleApply(player));
        }
    }

    @Override
    public void onDisable() {
        // On Folia we can't touch players from the disable (global) thread; Bukkit removes a
        // disabled plugin's attachments for us, so just drop our bookkeeping. On Paper we tidy up
        // explicitly, preserving the original behaviour.
        if (!Schedulers.isFolia()) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                removeAttachment(player);
            }
        }
        this.attachments.clear();
    }

    // ---- PermissionRecalculator -------------------------------------------------

    @Override
    public void recalculate(@NotNull UUID uuid) {
        Player player = Bukkit.getPlayer(uuid);
        if (player != null) {
            scheduleApply(player);
        }
    }

    @Override
    public void recalculateAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            scheduleApply(player);
        }
    }

    /**
     * Applies a player's permissions on <em>their</em> region thread (required on Folia; the global
     * thread may not touch entities), after the configured debounce. Safe to call from any thread.
     */
    private void scheduleApply(Player player) {
        var builder = Schedulers.entity(player);
        if (this.recalculateDelayTicks > 0) {
            builder.after(this.recalculateDelayTicks);
        }
        builder.run(() -> applyNow(player));
    }

    private void applyNow(Player player) {
        var user = this.manager.cachedUser(player.getUniqueId());
        if (user == null) {
            return; // still loading; the load callback will apply once ready
        }

        if (this.applyAttachments) {
            removeAttachment(player);

            Map<String, Boolean> resolved = this.manager.resolve(user, player.getWorld().getName());
            Map<String, Boolean> effective = this.expandWildcards ? expand(resolved) : resolved;

            PermissionAttachment attachment = player.addAttachment(plugin());
            for (Map.Entry<String, Boolean> entry : effective.entrySet()) {
                if (entry.getKey().equals("*")) {
                    continue; // the bare star is meaningless to a Bukkit attachment; it was expanded
                }
                attachment.setPermission(entry.getKey(), entry.getValue());
            }
            this.attachments.put(player.getUniqueId(), attachment);
            player.recalculatePermissions();
        }

        // Post-apply seam. Runs on the player's region thread (Folia-safe for player mutation such
        // as tab name) after permissions have been recalculated. Fires on join and on every rank
        // change. Hooks must not throw across each other.
        for (Consumer<Player> hook : this.applyHooks) {
            try {
                hook.accept(player);
            } catch (Exception e) {
                logger().error("Post-apply hook failed for {}", player.getName(), e);
            }
        }
    }

    /**
     * Registers a callback invoked at the end of {@link #applyNow(Player)} — on the player's region
     * thread, after their permissions are recalculated — on join and on every rank change. Used by
     * the display module to refresh the tab list name without polling. Thread-safe.
     *
     * @param hook the action to run with the freshly-applied player
     */
    public void onApply(@NotNull Consumer<Player> hook) {
        this.applyHooks.add(hook);
    }

    private void removeAttachment(Player player) {
        PermissionAttachment existing = this.attachments.remove(player.getUniqueId());
        if (existing != null) {
            player.removeAttachment(existing);
        }
    }

    /**
     * Expands wildcard nodes against the server's registered permissions. Wildcards are applied
     * from least to most specific, then explicit (non-wildcard) nodes override them.
     */
    private Map<String, Boolean> expand(Map<String, Boolean> resolved) {
        Set<String> serverPerms = new HashSet<>();
        for (Permission perm : Bukkit.getPluginManager().getPermissions()) {
            serverPerms.add(perm.getName().toLowerCase(java.util.Locale.ROOT));
        }

        Map<String, Boolean> out = new HashMap<>();
        List<Map.Entry<String, Boolean>> wildcards = resolved.entrySet().stream()
                .filter(e -> isWildcard(e.getKey()))
                .sorted(Comparator.comparingInt(e -> e.getKey().length())) // least specific first
                .toList();

        for (Map.Entry<String, Boolean> wildcard : wildcards) {
            boolean value = wildcard.getValue();
            String key = wildcard.getKey();
            if (key.equals("*")) {
                for (String sp : serverPerms) {
                    out.put(sp, value);
                }
            } else {
                String base = key.substring(0, key.length() - 1); // "a.b.*" -> "a.b."
                for (String sp : serverPerms) {
                    if (sp.startsWith(base)) {
                        out.put(sp, value);
                    }
                }
            }
            out.put(key, value); // keep the literal wildcard node too
        }

        for (Map.Entry<String, Boolean> entry : resolved.entrySet()) {
            if (!isWildcard(entry.getKey())) {
                out.put(entry.getKey(), entry.getValue());
            }
        }
        return out;
    }

    private static boolean isWildcard(String key) {
        return key.equals("*") || key.endsWith(".*");
    }
}
