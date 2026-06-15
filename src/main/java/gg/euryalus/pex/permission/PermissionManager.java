package gg.euryalus.pex.permission;

import gg.euryalus.pex.model.Group;
import gg.euryalus.pex.model.Node;
import gg.euryalus.pex.model.PermissionHolder;
import gg.euryalus.pex.model.User;
import gg.euryalus.scheduler.Schedulers;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import gg.euryalus.pex.storage.PexStorage;

/**
 * The heart of EuryalusPex: owns the in-memory model (groups + online users), the permission
 * resolution engine, and write-through persistence.
 *
 * <p>Resolution is weight-ordered: every group a user reaches (directly, through the default
 * group, or via transitive parents) is applied from lowest weight to highest, then the user's
 * own nodes last — so the user always wins, and among groups the heaviest wins. Wildcards
 * ({@code node.*}, {@code *}) and explicit negations ({@code value == false}) are honoured by
 * {@link #check(Map, String)}. The class is deliberately Bukkit-free; the {@code apply} step
 * lives behind {@link PermissionRecalculator}.</p>
 */
public final class PermissionManager {

    private final Plugin plugin;
    private volatile PexStorage storage;
    private final String defaultGroupName;

    private final Map<String, Group> groups = new ConcurrentHashMap<>();
    private final Map<UUID, User> users = new ConcurrentHashMap<>();
    private volatile PermissionRecalculator recalculator = PermissionRecalculator.NONE;

    public PermissionManager(@NotNull Plugin plugin, @NotNull PexStorage storage, @NotNull String defaultGroupName) {
        this.plugin = plugin;
        this.storage = storage;
        this.defaultGroupName = defaultGroupName.toLowerCase(Locale.ROOT);
    }

    /** Wires the Bukkit recalculation hook. */
    public void recalculator(@NotNull PermissionRecalculator recalculator) {
        this.recalculator = recalculator;
    }

    /** @return the active storage backend (e.g. for an importer to write through). */
    @NotNull
    public PexStorage storage() {
        return this.storage;
    }

    /**
     * Swaps the storage backend (closing the previous one). Used by {@code /pex reload} to
     * reconnect once database credentials are supplied.
     */
    public void storage(@NotNull PexStorage storage) {
        PexStorage previous = this.storage;
        this.storage = storage;
        if (previous != null && previous != storage) {
            previous.close();
        }
    }

    /**
     * Flushes every cached user to storage synchronously and closes the backend. Called on
     * plugin disable, when the async scheduler can no longer be relied upon.
     */
    public void shutdown() {
        for (User user : this.users.values()) {
            try {
                this.storage.saveUser(user);
            } catch (Exception e) {
                this.plugin.getSLF4JLogger().error("Failed to flush user {} on shutdown", user.uuid(), e);
            }
        }
        this.users.clear();
        this.storage.close();
    }

    // ---- lifecycle --------------------------------------------------------------

    /** Loads all groups from storage (blocking; called at enable) and guarantees the default group. */
    public void loadGroups() throws Exception {
        this.groups.clear();
        for (Group group : this.storage.loadGroups()) {
            this.groups.put(group.name(), group);
        }
        ensureDefaultGroup();
    }

    private void ensureDefaultGroup() {
        Group existing = this.groups.get(this.defaultGroupName);
        if (existing == null) {
            Group group = new Group(this.defaultGroupName);
            group.setDefault(true);
            this.groups.put(group.name(), group);
            saveGroup(group);
            this.plugin.getSLF4JLogger().info("Created default group '{}'.", this.defaultGroupName);
        } else if (!existing.isDefault()) {
            existing.setDefault(true);
            saveGroup(existing);
        }
    }

    /** @return the configured default-group name */
    @NotNull
    public String defaultGroupName() {
        return this.defaultGroupName;
    }

    // ---- groups -----------------------------------------------------------------

    @Nullable
    public Group group(@NotNull String name) {
        return this.groups.get(name.toLowerCase(Locale.ROOT));
    }

    @NotNull
    public Collection<Group> groups() {
        return this.groups.values();
    }

    /** Creates a group if absent (persisting it), otherwise returns the existing one. */
    @NotNull
    public Group createGroup(@NotNull String name) {
        return this.groups.computeIfAbsent(name.toLowerCase(Locale.ROOT), n -> {
            Group group = new Group(n);
            saveGroup(group);
            return group;
        });
    }

    /**
     * Inserts a fully-built group <em>only if</em> no group of that name already exists, persisting
     * it exactly once. Returns the freshly-inserted group, or {@code null} if one was already
     * present (in which case {@code prepared} is discarded and nothing is written).
     *
     * <p>Unlike {@link #createGroup(String)}, the caller hands over an already-populated {@link Group}
     * (weight, prefix, parents, nodes), so the group is persisted in one write rather than an empty
     * save followed by a second populated save — avoiding a race on the unordered async pool where
     * the empty write could land last and strip the group. Used by the default-ladder seeder; it is
     * non-destructive by construction, never overwriting an existing (possibly admin-edited) group.</p>
     *
     * <p>Must be called on the main thread (it mutates the model map); persistence is async.</p>
     */
    @Nullable
    public Group seedGroupIfAbsent(@NotNull Group prepared) {
        Group existing = this.groups.putIfAbsent(prepared.name(), prepared);
        if (existing != null) {
            return null;
        }
        saveGroup(prepared);
        return prepared;
    }

    /**
     * Deletes a group (unless it's the default), scrubbing it from every other holder's parents,
     * persisting the removal and recalculating online players.
     *
     * @return {@code false} if the group didn't exist or was the protected default
     */
    public boolean deleteGroup(@NotNull String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.equals(this.defaultGroupName)) {
            return false;
        }
        Group removed = this.groups.remove(lower);
        if (removed == null) {
            return false;
        }
        for (Group other : this.groups.values()) {
            other.removeParent(lower);
        }
        for (User user : this.users.values()) {
            user.removeParent(lower);
        }
        Schedulers.async().run(() -> {
            try {
                this.storage.deleteGroup(lower);
            } catch (Exception e) {
                this.plugin.getSLF4JLogger().error("Failed to delete group '{}'", lower, e);
            }
        });
        this.recalculator.recalculateAll();
        return true;
    }

    // ---- users ------------------------------------------------------------------

    /** @return the cached (online) user, or {@code null} */
    @Nullable
    public User cachedUser(@NotNull UUID uuid) {
        return this.users.get(uuid);
    }

    /**
     * Loads a user off-thread and caches it as online, invoking {@code whenLoaded} back on the
     * main thread. Used on player join.
     */
    public void loadOnlineUser(@NotNull UUID uuid, @Nullable String username, @NotNull Consumer<User> whenLoaded) {
        Schedulers.async().run(() -> {
            User user = loadUserBlocking(uuid, username);
            Schedulers.sync().run(() -> {
                this.users.put(uuid, user);
                whenLoaded.accept(user);
            });
        });
    }

    /** Saves and evicts a cached user (player quit). */
    public void unloadUser(@NotNull UUID uuid) {
        User user = this.users.remove(uuid);
        if (user != null) {
            saveUser(user);
        }
    }

    /**
     * Edits a user — online (mutate the cached copy) or offline (load off-thread, mutate, save) —
     * then persists and, if online, recalculates. {@code reply} runs on the main thread once the
     * edit has been applied.
     */
    public void editUser(@NotNull UUID uuid, @Nullable String username,
                         @NotNull Consumer<User> mutator, @NotNull Runnable reply) {
        User online = this.users.get(uuid);
        if (online != null) {
            mutator.accept(online);
            saveUser(online);
            this.recalculator.recalculate(uuid);
            reply.run();
            return;
        }
        Schedulers.async().run(() -> {
            User user = loadUserBlocking(uuid, username);
            Schedulers.sync().run(() -> {
                mutator.accept(user);
                saveUser(user);
                reply.run();
            });
        });
    }

    // ---- temporary rank grants (F3) ---------------------------------------------

    /**
     * Applies a timed rank grant to a user, REPLACING their permanent membership with {@code rank}
     * and recording the suspended baseline so it can be restored on expiry/revoke. Persisted in one
     * atomic user write (via {@link #editUser}) and recalculated if online.
     *
     * <p>Re-granting while a grant is already active preserves the ORIGINAL permanent baseline (see
     * {@link User#applyTempGrant}), so the restore target never degrades into an intermediate temp
     * rank.</p>
     *
     * <p><b>Caller must pre-validate the escalation guard</b> ({@link #canGrant}); this method
     * trusts that the rank is permitted, because the offline path mutates off the originating thread
     * where the granter's live data may not be reachable. The command/GUI layer re-validates on
     * every apply before calling here.</p>
     *
     * @param uuid      target user
     * @param username  best-known name (for the offline-load path), or {@code null}
     * @param rank      the group to grant; must exist
     * @param expiry    epoch ms when the grant lapses, or {@code 0} for a permanent (revocable) grant
     * @param grantedBy the granter's UUID, or {@code null} for console
     * @param reply     run on the main thread once applied
     */
    public void grantRank(@NotNull UUID uuid, @Nullable String username, @NotNull String rank,
                          long expiry, @Nullable UUID grantedBy, @NotNull Runnable reply) {
        String canonical = rank.toLowerCase(Locale.ROOT);
        editUser(uuid, username, u -> u.applyTempGrant(canonical, expiry, grantedBy), reply);
    }

    /**
     * Revokes an active temp grant, restoring the recorded baseline. No-op (still replies) if the
     * user has no grant. Persisted atomically and recalculated if online.
     */
    public void revokeGrant(@NotNull UUID uuid, @Nullable String username, @NotNull Runnable reply) {
        editUser(uuid, username, User::restoreTempGrant, reply);
    }

    /**
     * Sweeps every cached (online) user and unwinds any temp grant that has expired, restoring the
     * baseline, persisting, and recalculating so the player loses the rank promptly WITHOUT needing
     * to relog. Cheap and allocation-free in the common case (no expired grants); intended to be
     * called on a short fixed interval by the F3 sweep module.
     *
     * <p>The model mutation here runs on the caller's thread (the sweep schedules it on the global
     * region, which owns the {@code users} map); {@link #recalculate(UUID)} then re-applies the
     * player's permissions on THEIR region thread, which is the only Folia-safe place to touch the
     * player. The expiry-on-load path covers anyone offline.</p>
     *
     * @param now the instant to evaluate expiries against (epoch ms)
     * @return the number of grants restored this sweep
     */
    public int sweepExpiredGrants(long now) {
        int restored = 0;
        for (User user : this.users.values()) {
            var grant = user.tempGrant();
            if (grant == null || !grant.isExpired(now)) {
                continue;
            }
            String rank = grant.rank();
            user.restoreTempGrant();
            saveUser(user);                       // async, atomic single-user write
            this.recalculator.recalculate(user.uuid()); // re-applies on the player's region thread
            this.plugin.getSLF4JLogger().info("Temp grant '{}' expired for {} — restored baseline.",
                    rank, user.uuid());
            restored++;
        }
        return restored;
    }

    /**
     * @return the weight of the heaviest rank a (possibly offline) granter effectively holds — the
     *         ceiling the escalation guard measures against. Console / wildcard holders are handled
     *         by the command layer ({@link Integer#MAX_VALUE}); this is for player granters.
     */
    public int highestApplicableWeight(@NotNull User granter) {
        int max = Integer.MIN_VALUE;
        for (Group group : applicableGroups(granter)) { // includes default + transitive parents
            max = Math.max(max, group.weight());
        }
        return max;
    }

    /**
     * The core anti-escalation rule: a granter may grant {@code rank} only if its weight is STRICTLY
     * LESS than the granter's own highest applicable weight. Equal or heavier is rejected, so no one
     * can grant their own rank or above. A {@code wildcard} granter (console, or any holder of
     * {@code *}) bypasses the check entirely.
     *
     * @param granterCeiling the granter's highest applicable weight (see {@link #highestApplicableWeight})
     * @param wildcard       {@code true} if the granter holds {@code *} (or is console)
     * @param rank           the candidate rank
     * @return {@code true} if the grant is permitted
     */
    public boolean canGrant(int granterCeiling, boolean wildcard, @NotNull Group rank) {
        if (wildcard) {
            return true;
        }
        return rank.weight() < granterCeiling;
    }

    /**
     * @return every grantable rank for the given ceiling, heaviest first. With {@code wildcard} all
     *         groups are returned; otherwise only those strictly below {@code granterCeiling}. The
     *         default group is excluded — it is implicit and not a "rank" to hand out.
     */
    @NotNull
    public List<Group> grantableRanks(int granterCeiling, boolean wildcard) {
        List<Group> out = new ArrayList<>();
        for (Group group : this.groups.values()) {
            if (group.name().equals(this.defaultGroupName)) {
                continue;
            }
            if (wildcard || group.weight() < granterCeiling) {
                out.add(group);
            }
        }
        out.sort(Comparator.comparingInt((Group g) -> g.weight()).reversed().thenComparing(Group::name));
        return out;
    }

    /**
     * The grant authority a particular granter wields: the heaviest rank weight they hold (the
     * escalation ceiling) and whether they hold the universal {@code *} wildcard (which bypasses the
     * ceiling). Resolve one with {@link #authorityOf(User)} for a player; the command layer uses a
     * fixed {@link #CONSOLE} authority for console senders.
     */
    public record GrantAuthority(int ceiling, boolean wildcard) {
    }

    /** Console (and the bare-{@code *} case): may grant anything. */
    public static final GrantAuthority CONSOLE = new GrantAuthority(Integer.MAX_VALUE, true);

    /**
     * Computes a player granter's authority from the live model: their heaviest applicable rank
     * weight, and whether their resolved permissions include a {@code true} universal {@code *}.
     * Reading {@code *} from the resolved map (not {@code player.hasPermission}) is deliberate — the
     * Bukkit attachment may have EXPANDED {@code *} into concrete nodes, so the literal star is the
     * reliable signal that the granter truly holds the universal grant.
     */
    @NotNull
    public GrantAuthority authorityOf(@NotNull User granter) {
        boolean wildcard = Boolean.TRUE.equals(resolve(granter, null).get("*"));
        return new GrantAuthority(highestApplicableWeight(granter), wildcard);
    }

    /**
     * Loads a user read-only — cached copy if online, else off-thread — and hands it to
     * {@code action} on the main thread without persisting. Used by info commands.
     */
    public void viewUser(@NotNull UUID uuid, @Nullable String username, @NotNull Consumer<User> action) {
        User online = this.users.get(uuid);
        if (online != null) {
            action.accept(online);
            return;
        }
        Schedulers.async().run(() -> {
            User user = loadUserBlocking(uuid, username);
            Schedulers.sync().run(() -> action.accept(user));
        });
    }

    private User loadUserBlocking(UUID uuid, String username) {
        User user;
        try {
            user = this.storage.loadUser(uuid);
        } catch (Exception e) {
            this.plugin.getSLF4JLogger().error("Failed to load user {}", uuid, e);
            user = new User(uuid);
        }
        if (username != null) {
            user.username(username);
        }
        long now = System.currentTimeMillis();
        user.purgeExpired(now);
        // Integrity: a temp rank grant is privilege that must end on time even across a downtime. If
        // the grant lapsed while the server was down (or between loads), unwind it BEFORE the user is
        // used, and persist the restored state so disk no longer shows expired power. Without this, a
        // player whose Admin grant expired offline would load still holding [admin].
        if (user.tempGrant() != null && user.tempGrant().isExpired(now)) {
            String rank = user.tempGrant().rank();
            user.restoreTempGrant();
            try {
                this.storage.saveUser(user); // blocking is fine: we're already off-thread here
            } catch (Exception e) {
                this.plugin.getSLF4JLogger().error("Failed to persist expiry-on-load restore for {}", uuid, e);
            }
            this.plugin.getSLF4JLogger().info("Restored expired temp grant '{}' on load for {}.", rank, uuid);
        }
        return user;
    }

    // ---- persistence (write-through, async) -------------------------------------

    public void saveGroup(@NotNull Group group) {
        Schedulers.async().run(() -> {
            try {
                this.storage.saveGroup(group);
            } catch (Exception e) {
                this.plugin.getSLF4JLogger().error("Failed to save group '{}'", group.name(), e);
            }
        });
    }

    public void saveUser(@NotNull User user) {
        Schedulers.async().run(() -> {
            try {
                this.storage.saveUser(user);
            } catch (Exception e) {
                this.plugin.getSLF4JLogger().error("Failed to save user {}", user.uuid(), e);
            }
        });
    }

    /** Persists a group edit and rebuilds every online player (a group can affect many). */
    public void persistAndRecalc(@NotNull Group group) {
        saveGroup(group);
        this.recalculator.recalculateAll();
    }

    public void recalculate(@NotNull UUID uuid) {
        this.recalculator.recalculate(uuid);
    }

    public void recalculateAll() {
        this.recalculator.recalculateAll();
    }

    // ---- resolution -------------------------------------------------------------

    /**
     * @return every group applicable to {@code user}, ordered from lowest to highest priority
     *         (weight ascending). Includes the default group and transitive parents.
     */
    @NotNull
    public List<Group> applicableGroups(@NotNull User user) {
        LinkedHashSet<String> visited = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.addAll(user.parents());
        queue.add(this.defaultGroupName);

        List<Group> result = new ArrayList<>();
        while (!queue.isEmpty()) {
            String name = queue.poll().toLowerCase(Locale.ROOT);
            if (!visited.add(name)) {
                continue;
            }
            Group group = this.groups.get(name);
            if (group == null) {
                continue;
            }
            result.add(group);
            for (String parent : group.parents()) {
                if (!visited.contains(parent.toLowerCase(Locale.ROOT))) {
                    queue.add(parent);
                }
            }
        }
        result.sort(Comparator.comparingInt((Group g) -> g.weight()).thenComparing(Group::name));
        return result;
    }

    /**
     * Resolves a user's effective permissions in the given world.
     *
     * @param world the world name, or {@code null} for a global resolution
     * @return permission &rarr; value, including any wildcard keys
     */
    @NotNull
    public Map<String, Boolean> resolve(@NotNull User user, @Nullable String world) {
        long now = System.currentTimeMillis();
        Map<String, Boolean> out = new HashMap<>();
        for (Group group : applicableGroups(user)) { // low -> high priority
            applyNodes(out, group, world, now);
        }
        applyNodes(out, user, world, now); // the user always wins
        return out;
    }

    private static void applyNodes(Map<String, Boolean> out, PermissionHolder holder, String world, long now) {
        for (Node node : holder.nodes()) {
            if (node.isExpired(now) || !node.appliesIn(world)) {
                continue;
            }
            out.put(node.permission(), node.value());
        }
    }

    /**
     * Tri-state check against a resolved map: exact node first, then progressively broader
     * wildcards ({@code a.b.*}, {@code a.*}, {@code *}).
     *
     * @return {@code TRUE}/{@code FALSE} if defined, or {@code null} if unset
     */
    @Nullable
    public static Boolean check(@NotNull Map<String, Boolean> resolved, @NotNull String permission) {
        String perm = permission.toLowerCase(Locale.ROOT);
        Boolean direct = resolved.get(perm);
        if (direct != null) {
            return direct;
        }
        String node = perm;
        int idx;
        while ((idx = node.lastIndexOf('.')) >= 0) {
            node = node.substring(0, idx);
            Boolean wildcard = resolved.get(node + ".*");
            if (wildcard != null) {
                return wildcard;
            }
        }
        return resolved.get("*");
    }

    /** @return the prefix for a user (their override, else the heaviest group's prefix), or {@code null} */
    /**
     * Resolves a (possibly offline) user's permissions off-thread. Returns immediately with the
     * cached resolution if the user is online.
     */
    @NotNull
    public java.util.concurrent.CompletableFuture<Map<String, Boolean>> resolveAsync(
            @NotNull UUID uuid, @Nullable String world) {
        User cached = this.users.get(uuid);
        if (cached != null) {
            return java.util.concurrent.CompletableFuture.completedFuture(resolve(cached, world));
        }
        java.util.concurrent.CompletableFuture<Map<String, Boolean>> future =
                new java.util.concurrent.CompletableFuture<>();
        Schedulers.async().run(() -> future.complete(resolve(loadUserBlocking(uuid, null), world)));
        return future;
    }

    @Nullable
    public String prefix(@NotNull User user, @Nullable String world) {
        return user.prefix() != null ? user.prefix() : metaFromGroups(user, true);
    }

    /** @return the suffix for a user (their override, else the heaviest group's suffix), or {@code null} */
    @Nullable
    public String suffix(@NotNull User user, @Nullable String world) {
        return user.suffix() != null ? user.suffix() : metaFromGroups(user, false);
    }

    private String metaFromGroups(User user, boolean prefix) {
        Group best = null;
        for (Group group : applicableGroups(user)) { // ascending weight
            String value = prefix ? group.prefix() : group.suffix();
            if (value != null) {
                best = group; // later (heavier) groups override
            }
        }
        if (best == null) {
            return null;
        }
        return prefix ? best.prefix() : best.suffix();
    }
}
