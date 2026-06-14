package gg.euryalus.pex.model;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * A player's permission holder, keyed by {@link UUID}.
 *
 * <p>A user's {@link #parents() parents} are the groups they belong to. Beyond that they may
 * carry their own ad-hoc {@link Node}s and an optional prefix/suffix override that wins over
 * any group meta.</p>
 */
public final class User extends PermissionHolder {

    private final UUID uuid;
    private String username;
    private String primaryGroup;
    private String prefix;
    private String suffix;

    public User(@NotNull UUID uuid) {
        this.uuid = uuid;
    }

    @NotNull
    @Override
    public String identifier() {
        return this.uuid.toString();
    }

    @NotNull
    public UUID uuid() {
        return this.uuid;
    }

    /** @return the last-seen username, or {@code null} if never recorded */
    @Nullable
    public String username() {
        return this.username;
    }

    public void username(@Nullable String username) {
        this.username = username;
    }

    /** @return the group this user is primarily shown as belonging to, or {@code null} for the default */
    @Nullable
    public String primaryGroup() {
        return this.primaryGroup;
    }

    public void primaryGroup(@Nullable String primaryGroup) {
        this.primaryGroup = primaryGroup;
    }

    /** @return a per-user prefix override that wins over group prefixes, or {@code null} */
    @Nullable
    public String prefix() {
        return this.prefix;
    }

    public void prefix(@Nullable String prefix) {
        this.prefix = prefix;
    }

    @Nullable
    public String suffix() {
        return this.suffix;
    }

    public void suffix(@Nullable String suffix) {
        this.suffix = suffix;
    }
}
