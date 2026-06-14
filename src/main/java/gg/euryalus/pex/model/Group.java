package gg.euryalus.pex.model;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * A named permission holder that users (and other groups) inherit from.
 *
 * <p>Beyond its own {@link Node}s and parent groups, a group carries presentation metadata:
 * a {@link #weight()} (higher wins when two groups disagree on a permission or supply
 * competing prefixes), an optional {@link #prefix()}/{@link #suffix()} for chat, and a
 * {@link #isDefault()} flag marking the group every player implicitly inherits.</p>
 */
public final class Group extends PermissionHolder {

    private final String name;
    private String displayName;
    private String prefix;
    private String suffix;
    private int weight;
    private boolean defaultGroup;

    public Group(@NotNull String name) {
        this.name = name.toLowerCase(Locale.ROOT);
    }

    @NotNull
    @Override
    public String identifier() {
        return this.name;
    }

    /** @return the canonical, lower-cased group name */
    @NotNull
    public String name() {
        return this.name;
    }

    @Nullable
    public String displayName() {
        return this.displayName;
    }

    public void displayName(@Nullable String displayName) {
        this.displayName = displayName;
    }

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

    public int weight() {
        return this.weight;
    }

    public void weight(int weight) {
        this.weight = weight;
    }

    public boolean isDefault() {
        return this.defaultGroup;
    }

    public void setDefault(boolean defaultGroup) {
        this.defaultGroup = defaultGroup;
    }
}
