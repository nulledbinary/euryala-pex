package gg.euryalus.pex.seed;

import gg.euryalus.pex.model.Group;
import gg.euryalus.pex.model.Node;
import gg.euryalus.pex.permission.PermissionManager;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;

/**
 * Seeds the out-of-the-box staff rank ladder (F2) into the live {@link PermissionManager} on
 * plugin enable, so a fresh install ships a complete, fully-editable hierarchy in the per-group
 * YAML store ({@code groups/<name>.yml}) rather than an empty one.
 *
 * <p>The ladder is <em>cumulative</em>: each rank inherits the one below it through
 * {@link Group#parents()}, and resolution is weight-ordered (heaviest wins) in
 * {@link PermissionManager#applicableGroups}. Only NEW permission nodes are granted at each tier,
 * because every lower tier is already inherited.</p>
 *
 * <h2>Integrity contract</h2>
 * <ul>
 *   <li><b>Non-destructive / idempotent.</b> A rank is only created when its group does not already
 *       exist; {@link PermissionManager#seedGroupIfAbsent(Group)} performs the check-and-insert
 *       atomically and persists exactly once. An admin-edited group is never touched, so this is
 *       safe to run on every enable. Mirrors the spirit of {@code ensureDefaultGroup()}.</li>
 *   <li><b>Does not disturb the default group.</b> Seeding runs alongside {@code ensureDefaultGroup()};
 *       {@code trainee} declares no parent because every user already inherits {@code default}
 *       implicitly in {@link PermissionManager#applicableGroups}.</li>
 *   <li><b>Main-thread model mutation.</b> All model writes happen on the enable (main) thread;
 *       persistence is delegated to {@link PermissionManager#seedGroupIfAbsent(Group)}, which saves
 *       async. No new threads, no blocking I/O here.</li>
 * </ul>
 *
 * <h2>Permission nodes</h2>
 * Only permission nodes that are actually registered somewhere in the suite are assigned, so no
 * grant resolves to nothing:
 * <ul>
 *   <li>{@code euryalus.command} — root gate for {@code /euryalus} (Euryalus core).</li>
 *   <li>{@code euryalus.command.services} — core service-registry diagnostics subcommand.</li>
 *   <li>{@code euryalus.plugins.viewall} — unfiltered {@code /plugins} &amp; {@code /version}
 *       (declared {@code default: op} in the core's plugin.yml).</li>
 *   <li>{@code euryalusmcmmo.admin} — all mcMMO admin commands.</li>
 *   <li>{@code euryaluspex.admin} — all {@code /pex} admin commands.</li>
 *   <li>{@code *} — universal grant for {@code owner}.</li>
 * </ul>
 * {@code euryalus.fly} and {@code euryalus.speed} are granted from {@code trainee} upward as
 * spec-mandated staff QoL nodes. They are NOT yet registered by any feature — see the TODO in
 * {@link #RANKS}. Tiers needing moderation capabilities that have no real node yet carry a
 * commented placeholder rather than a fabricated node (see {@link Rank#placeholder}).
 */
public final class DefaultRankLadder {

    private DefaultRankLadder() {
    }

    /**
     * One rung of the ladder. {@code parent} is the (single) group directly below it, or
     * {@code null} for the bottom rung. {@code newNodes} are the permission nodes introduced AT
     * this tier only (lower tiers are inherited). {@code placeholder} documents a moderation
     * capability this tier should eventually grant once a real node exists for it — it is a
     * follow-up note, never a fabricated grant.
     */
    private record Rank(@NotNull String name, int weight, String parent, @NotNull String prefix,
                        @NotNull String[] newNodes, String placeholder) {
    }

    /**
     * The 8-rank ladder, bottom (lightest) to top (heaviest). Weights, parents and prefixes are
     * the F2 defaults; prefixes are Hypixel-style {@code &}-coded tags and remain admin-editable
     * once written to disk.
     */
    private static final Rank[] RANKS = {
            // trainee: bottom rung, no parent (every user already inherits `default`).
            // Grants core command access + staff QoL fly/speed.
            // TODO(F-followup): euryalus.fly / euryalus.speed are not yet registered by any feature
            //   (no plugin.yml entry, no command-framework node). Register them (and the /fly, /speed
            //   commands that gate on them) so these grants resolve to a real capability.
            new Rank("trainee", 30, null, "&eTRAINEE",
                    new String[]{"euryalus.fly", "euryalus.speed", "euryalus.command"},
                    null),
            // jrmod: first moderation tier. No real low-level moderation node exists yet.
            new Rank("jrmod", 40, "trainee", "&2JR. MOD",
                    new String[]{},
                    "TODO(F-followup): grant a basic moderation node (e.g. euryalus.mod.kick/mute) "
                            + "once such a node is registered."),
            // mod: staff visibility into the true /plugins & /version output.
            new Rank("mod", 50, "jrmod", "&2MOD",
                    new String[]{"euryalus.plugins.viewall"},
                    null),
            // srmod: senior moderation. No dedicated real node yet.
            new Rank("srmod", 60, "mod", "&2SR. MOD",
                    new String[]{},
                    "TODO(F-followup): grant a senior moderation node (e.g. euryalus.mod.ban) "
                            + "once such a node is registered."),
            // jradmin: mcMMO administration.
            new Rank("jradmin", 70, "srmod", "&cJR. ADMIN",
                    new String[]{"euryalusmcmmo.admin"},
                    null),
            // admin: permission administration + core service diagnostics.
            new Rank("admin", 80, "jradmin", "&cADMIN",
                    new String[]{"euryaluspex.admin", "euryalus.command.services"},
                    null),
            // sradmin: server administration tier. No dedicated real node yet.
            new Rank("sradmin", 90, "admin", "&cSR. ADMIN",
                    new String[]{},
                    "TODO(F-followup): grant a server-admin node (e.g. euryalus.admin.*) once such "
                            + "a node is registered."),
            // owner: universal grant. `*` covers everything regardless of registration.
            new Rank("owner", 100, "sradmin", "&4&lOWNER",
                    new String[]{"*"},
                    null),
    };

    /**
     * Seeds every absent rank in {@link #RANKS}. Idempotent and non-destructive: existing groups
     * (including any an admin has edited) are left untouched.
     *
     * <p>Must run on the main thread, after {@code loadGroups()} / {@code ensureDefaultGroup()}.</p>
     *
     * @param manager the live permission manager
     * @param log     plugin logger, for a one-line summary per seeded/placeholder rank
     */
    public static void seed(@NotNull PermissionManager manager, @NotNull Logger log) {
        int created = 0;
        for (Rank rank : RANKS) {
            // Build the group fully BEFORE handing it to the manager, so it is persisted in a single
            // write. seedGroupIfAbsent is the non-destructive guard: if the group already exists
            // (e.g. an admin-edited one), `prepared` is discarded and nothing is written.
            Group prepared = new Group(rank.name());
            prepared.weight(rank.weight());
            prepared.prefix(rank.prefix());
            if (rank.parent() != null) {
                prepared.addParent(rank.parent());
            }
            for (String node : rank.newNodes()) {
                prepared.setNode(Node.permanent(node, true));
            }
            if (manager.seedGroupIfAbsent(prepared) == null) {
                continue; // already present — never overwrite
            }
            created++;
            if (rank.placeholder() != null) {
                log.warn("Seeded rank '{}' with no moderation node yet — {}", rank.name(), rank.placeholder());
            }
        }
        if (created > 0) {
            log.info("Seeded {} default rank(s) into the permission ladder.", created);
        }
    }
}
