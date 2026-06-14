package gg.euryalus.pex.api;

import gg.euryalus.pex.model.Node;
import gg.euryalus.pex.model.User;
import gg.euryalus.pex.permission.PermissionManager;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Default {@link PermissionService} implementation, delegating to the {@link PermissionManager}.
 */
public final class PexPermissionService implements PermissionService {

    private final PermissionManager manager;

    public PexPermissionService(@NotNull PermissionManager manager) {
        this.manager = manager;
    }

    @Override
    public boolean has(@NotNull Player player, @NotNull String permission) {
        User user = this.manager.cachedUser(player.getUniqueId());
        if (user == null) {
            return player.hasPermission(permission); // not loaded yet; trust Bukkit's view
        }
        return Boolean.TRUE.equals(
                PermissionManager.check(this.manager.resolve(user, player.getWorld().getName()), permission));
    }

    @NotNull
    @Override
    public CompletableFuture<Boolean> has(@NotNull UUID uuid, @NotNull String permission) {
        return this.manager.resolveAsync(uuid, null)
                .thenApply(resolved -> Boolean.TRUE.equals(PermissionManager.check(resolved, permission)));
    }

    @NotNull
    @Override
    public Optional<String> prefix(@NotNull Player player) {
        User user = this.manager.cachedUser(player.getUniqueId());
        return user == null ? Optional.empty()
                : Optional.ofNullable(this.manager.prefix(user, player.getWorld().getName()));
    }

    @NotNull
    @Override
    public Optional<String> suffix(@NotNull Player player) {
        User user = this.manager.cachedUser(player.getUniqueId());
        return user == null ? Optional.empty()
                : Optional.ofNullable(this.manager.suffix(user, player.getWorld().getName()));
    }

    @NotNull
    @Override
    public Set<String> groups() {
        return this.manager.groups().stream()
                .map(g -> g.name())
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public boolean groupExists(@NotNull String group) {
        return this.manager.group(group) != null;
    }

    @NotNull
    @Override
    public List<String> groupsOf(@NotNull Player player) {
        User user = this.manager.cachedUser(player.getUniqueId());
        if (user == null || user.parents().isEmpty()) {
            return List.of(this.manager.defaultGroupName());
        }
        return new ArrayList<>(user.parents());
    }

    @Override
    public void setUserPermission(@NotNull UUID uuid, @NotNull String permission, boolean value) {
        this.manager.editUser(uuid, null,
                user -> user.setNode(Node.permanent(permission, value)), () -> {});
    }

    @Override
    public void unsetUserPermission(@NotNull UUID uuid, @NotNull String permission) {
        this.manager.editUser(uuid, null,
                user -> user.removeNode(permission, null), () -> {});
    }

    @Override
    public void addUserToGroup(@NotNull UUID uuid, @NotNull String group) {
        this.manager.editUser(uuid, null, user -> user.addParent(group), () -> {});
    }

    @Override
    public void removeUserFromGroup(@NotNull UUID uuid, @NotNull String group) {
        this.manager.editUser(uuid, null, user -> user.removeParent(group), () -> {});
    }
}
