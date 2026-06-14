package gg.euryalus.pex.storage;

import gg.euryalus.pex.model.Group;
import gg.euryalus.pex.model.User;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.UUID;

/**
 * A no-op {@link PexStorage} used as a fallback when the database can't be reached. Everything
 * lives in the {@code PermissionManager}'s in-memory model and is lost on restart — but the
 * server still boots and the plugin still functions, so an admin can fix the connection and
 * reload rather than being locked out.
 */
public final class MemoryStorage implements PexStorage {

    @Override
    public void init() {
    }

    @NotNull
    @Override
    public List<Group> loadGroups() {
        return List.of();
    }

    @NotNull
    @Override
    public User loadUser(@NotNull UUID uuid) {
        return new User(uuid);
    }

    @Override
    public void saveGroup(@NotNull Group group) {
    }

    @Override
    public void deleteGroup(@NotNull String name) {
    }

    @Override
    public void saveUser(@NotNull User user) {
    }

    @Override
    public void close() {
    }
}
