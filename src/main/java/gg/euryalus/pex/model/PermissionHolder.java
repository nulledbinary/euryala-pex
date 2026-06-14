package gg.euryalus.pex.model;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Common base for anything that owns permission {@link Node}s and inherits from groups &mdash;
 * both {@link Group}s and {@link User}s.
 *
 * <p>Collections are thread-safe: the in-memory model is mutated on the main thread, but the
 * storage layer snapshots it from async threads when persisting.</p>
 */
public abstract class PermissionHolder {

    /** Permission nodes owned directly by this holder. */
    protected final List<Node> nodes = new CopyOnWriteArrayList<>();
    /** Names (lower-cased) of the groups this holder inherits from. */
    protected final Set<String> parents = ConcurrentHashMap.newKeySet();

    /** @return a stable identifier for logging/storage (group name or user UUID) */
    @NotNull
    public abstract String identifier();

    /** @return a live view of this holder's own nodes */
    @NotNull
    public List<Node> nodes() {
        return this.nodes;
    }

    /** @return a live view of this holder's inherited group names (lower-cased) */
    @NotNull
    public Set<String> parents() {
        return this.parents;
    }

    /**
     * Adds (or replaces) a node. A new node supersedes any existing one with the same
     * permission + world, so setting {@code true} then {@code false} flips the value rather
     * than stacking two contradictory nodes.
     *
     * @return the node that was added
     */
    @NotNull
    public Node setNode(@NotNull Node node) {
        removeNode(node.permission(), node.world());
        this.nodes.add(node);
        return node;
    }

    /**
     * Removes the node matching {@code permission} (+ {@code world}, null = global), if present.
     *
     * @return {@code true} if a node was removed
     */
    public boolean removeNode(@NotNull String permission, @Nullable String world) {
        String perm = permission.toLowerCase(Locale.ROOT);
        String w = (world == null || world.isBlank()) ? null : world;
        return this.nodes.removeIf(n -> n.permission().equals(perm)
                && java.util.Objects.equals(n.world(), w));
    }

    /** Adds a parent group (inheritance). Names are stored lower-cased. */
    public boolean addParent(@NotNull String group) {
        return this.parents.add(group.toLowerCase(Locale.ROOT));
    }

    /** Removes a parent group. */
    public boolean removeParent(@NotNull String group) {
        return this.parents.remove(group.toLowerCase(Locale.ROOT));
    }

    /** Drops every expired node relative to {@code now} (epoch ms); returns how many were removed. */
    public int purgeExpired(long now) {
        int before = this.nodes.size();
        this.nodes.removeIf(n -> n.isExpired(now));
        return before - this.nodes.size();
    }
}
