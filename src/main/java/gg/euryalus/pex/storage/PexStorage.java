package gg.euryalus.pex.storage;

import gg.euryalus.pex.model.Group;
import gg.euryalus.pex.model.User;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.UUID;

/**
 * Persistence boundary for the permission model. Implementations are expected to be safe to
 * call from async threads; the manager never touches them on the main thread.
 */
public interface PexStorage extends AutoCloseable {

    /** Opens the connection pool and creates the schema if absent. */
    void init() throws Exception;

    /** @return every group on record (groups are few, so they are loaded eagerly) */
    @NotNull
    List<Group> loadGroups() throws Exception;

    /**
     * Loads a single user and all of its data.
     *
     * @return the populated user, or a fresh empty {@link User} if none is stored yet
     */
    @NotNull
    User loadUser(@NotNull UUID uuid) throws Exception;

    /** Persists the whole group (metadata, nodes, parents), replacing what was stored. */
    void saveGroup(@NotNull Group group) throws Exception;

    /** Deletes a group and its membership/permission rows. */
    void deleteGroup(@NotNull String name) throws Exception;

    /** Persists the whole user (metadata, nodes, group membership), replacing what was stored. */
    void saveUser(@NotNull User user) throws Exception;

    @Override
    void close();
}
