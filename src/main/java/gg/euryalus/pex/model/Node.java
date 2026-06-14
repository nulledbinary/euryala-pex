package gg.euryalus.pex.model;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;

/**
 * A single permission assignment held by a {@link PermissionHolder}.
 *
 * <p>A node grants ({@code value == true}) or negates ({@code value == false}) a permission,
 * optionally scoped to one world and optionally expiring at a wall-clock instant.</p>
 *
 * @param permission the permission string, always lower-cased; may be a wildcard
 *                   ({@code "*"} or {@code "some.node.*"})
 * @param value      {@code true} to grant, {@code false} to explicitly deny
 * @param world      the world this node applies in, or {@code null}/empty for all worlds
 * @param expiry     epoch milliseconds at which this node stops applying, or {@code 0} for permanent
 */
public record Node(@NotNull String permission, boolean value, @Nullable String world, long expiry) {

    public Node {
        Objects.requireNonNull(permission, "permission");
        permission = permission.toLowerCase(Locale.ROOT);
        if (world != null && world.isBlank()) {
            world = null;
        }
    }

    /** A permanent, global grant of {@code permission}. */
    @NotNull
    public static Node permanent(@NotNull String permission, boolean value) {
        return new Node(permission, value, null, 0L);
    }

    /** @return {@code true} if this node expires at some instant */
    public boolean isTemporary() {
        return this.expiry > 0L;
    }

    /** @return {@code true} if this node's expiry has passed relative to {@code now} (epoch ms) */
    public boolean isExpired(long now) {
        return this.expiry > 0L && this.expiry <= now;
    }

    /** @return {@code true} if this node is global or scoped to {@code contextWorld} */
    public boolean appliesIn(@Nullable String contextWorld) {
        return this.world == null || this.world.equalsIgnoreCase(contextWorld);
    }

    /** @return {@code true} if the permission ends in {@code .*} or is the universal {@code *} */
    public boolean isWildcard() {
        return this.permission.equals("*") || this.permission.endsWith(".*");
    }
}
