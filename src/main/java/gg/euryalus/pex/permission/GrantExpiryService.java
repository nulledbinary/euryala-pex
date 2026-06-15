package gg.euryalus.pex.permission;

import gg.euryalus.plugin.AbstractModule;
import gg.euryalus.scheduler.Schedulers;
import org.jetbrains.annotations.NotNull;

/**
 * The live half of the F3 temp-grant expiry guarantee: a short fixed-interval sweep over online
 * users that unwinds any grant whose expiry has passed, so an expired Admin loses OP promptly
 * WITHOUT needing to relog. The other half — grants that lapse while the server is down — is handled
 * on user load in {@link PermissionManager} (mirroring how expired nodes are purged there).
 *
 * <p>The sweep runs on the global region thread, which owns the manager's cached-user map; the
 * per-player permission re-apply it triggers is dispatched onto each player's own region thread by
 * {@link AttachmentService}, the only Folia-safe place to touch a player. The task is bound to this
 * module, so it is cancelled cleanly on disable.</p>
 *
 * <p>A temporary privilege that outlived its expiry is a security hole of the same family as a dupe:
 * unearned power. The interval defaults to one second — tight enough that "expires exactly on time"
 * holds in practice, cheap enough to run forever (it allocates nothing when no grant is expiring).</p>
 */
public final class GrantExpiryService extends AbstractModule {

    private final PermissionManager manager;
    private final long intervalTicks;

    /**
     * @param manager       the live permission manager
     * @param intervalTicks how often to sweep, in server ticks (clamped to a sane floor of 1 tick)
     */
    public GrantExpiryService(@NotNull PermissionManager manager, long intervalTicks) {
        this.manager = manager;
        this.intervalTicks = Math.max(1L, intervalTicks);
    }

    @NotNull
    @Override
    public String name() {
        return "GrantExpiry";
    }

    @Override
    public void onEnable() {
        // Bound to this module, so the CompositeTerminable cancels it on disable (see AbstractModule).
        bind(Schedulers.sync().every(this.intervalTicks).run(t ->
                this.manager.sweepExpiredGrants(System.currentTimeMillis())));
    }
}
