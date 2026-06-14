package gg.euryalus.pex.api;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The public face of EuryalusPex, published through the Euryalus {@code ServiceRegistry}:
 *
 * <pre>{@code
 * PermissionService perms = Euryalus.services().require(PermissionService.class);
 * if (perms.has(player, "myplugin.fly")) { ... }
 * }</pre>
 *
 * <p>Most plugins won't even need this — resolved permissions are pushed onto Bukkit, so a plain
 * {@code player.hasPermission(...)} already reflects EuryalusPex. This interface adds programmatic
 * group/meta access and offline edits for plugins that manage permissions themselves.</p>
 */
public interface PermissionService {

    /** @return whether an online player has {@code permission} (resolved in their current world) */
    boolean has(@NotNull Player player, @NotNull String permission);

    /** @return a future for whether a (possibly offline) user has {@code permission} globally */
    @NotNull
    CompletableFuture<Boolean> has(@NotNull UUID uuid, @NotNull String permission);

    /** @return the player's effective chat prefix, if any */
    @NotNull
    Optional<String> prefix(@NotNull Player player);

    /** @return the player's effective chat suffix, if any */
    @NotNull
    Optional<String> suffix(@NotNull Player player);

    /** @return every group name on the server */
    @NotNull
    Set<String> groups();

    /** @return whether a group with this name exists */
    boolean groupExists(@NotNull String group);

    /** @return the groups an online player belongs to (the default group if they have no others) */
    @NotNull
    List<String> groupsOf(@NotNull Player player);

    /** Grants or denies a permission to a user (online or offline); persisted and re-applied. */
    void setUserPermission(@NotNull UUID uuid, @NotNull String permission, boolean value);

    /** Removes a user's own permission node (online or offline). */
    void unsetUserPermission(@NotNull UUID uuid, @NotNull String permission);

    /** Adds a user to a group (online or offline); persisted and re-applied. */
    void addUserToGroup(@NotNull UUID uuid, @NotNull String group);

    /** Removes a user from a group (online or offline). */
    void removeUserFromGroup(@NotNull UUID uuid, @NotNull String group);
}
