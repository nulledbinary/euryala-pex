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
        user.purgeExpired(System.currentTimeMillis());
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
