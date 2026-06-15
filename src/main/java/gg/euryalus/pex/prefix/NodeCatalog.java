package gg.euryalus.pex.prefix;

import gg.euryalus.config.ConfigFile;
import org.bukkit.Bukkit;
import org.bukkit.permissions.Permission;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The read-only node universe behind the {@code /prefix} permission picker: which permission nodes
 * may be offered at all, and what each one means in plain language.
 *
 * <p>It answers three questions, all granter/target-agnostic (the per-granter "can you grant this"
 * check lives in {@link PrefixSession}):</p>
 * <ul>
 *   <li>{@link #candidateNodes()} — the server's registered permissions, minus wildcard-shaped nodes
 *       (never grantable through a point-and-click GUI) and minus the {@link #isProtected protected}
 *       denylist.</li>
 *   <li>{@link #isProtected(String)} — whether a node is permission-management / escalation power that
 *       this tool must never hand out, so the picker only ever deals in feature/cosmetic perks.</li>
 *   <li>{@link #describe(String)} — the plain-language description shown in the picker.</li>
 * </ul>
 *
 * <h2>Why the denylist has an always-on core</h2>
 * The escalation-critical denials ({@link #BUILTIN_PROTECTED}) are baked in and merged with the
 * admin's config list, never replaced by it. Clearing or mis-editing {@code prefix-editor.protected-nodes}
 * therefore cannot expose {@code euryaluspex.*} (which includes {@code euryaluspex.admin}/{@code .grant})
 * or the op nodes — the picker can never become a privilege-escalation surface through a config typo.
 *
 * <p>Config (denylist + description overrides) is read once at construction, mirroring how the engine's
 * attachment options are read at enable; {@code /pex reload} picks up rank/data changes but a restart is
 * needed to re-read these. Descriptions fall back to {@link Permission#getDescription()}.</p>
 */
public final class NodeCatalog {

    /**
     * Denials that are ALWAYS in force, regardless of config. These are the nodes whose grant would be a
     * privilege escalation, so they must never be reachable through the picker even if an admin empties
     * the configurable list. {@code euryaluspex.*} covers {@code euryaluspex.admin} and
     * {@code euryaluspex.grant}; the op nodes are direct operator power. Bare {@code *} is deliberately
     * NOT here as a "protect everything" rule — wildcard-shaped nodes are already unconditionally
     * non-grantable (see {@link #isWildcardShape}).
     */
    private static final String[] BUILTIN_PROTECTED = {
            "euryaluspex.*",
            "minecraft.command.op",
            "minecraft.command.deop",
    };

    /** Lower-cased exact-match protected nodes. */
    private final Set<String> protectedExact = new HashSet<>();
    /** Lower-cased {@code base} values from {@code base.*} rules; a node is protected if it equals the
     *  base or starts with {@code base + "."}. */
    private final List<String> protectedPrefixes = new ArrayList<>();
    /** Lower-cased node → admin-supplied description override. */
    private final Map<String, String> descriptionOverrides = new HashMap<>();

    /**
     * @param config the plugin config; {@code prefix-editor.protected-nodes} (a string list of exact
     *               nodes and {@code base.*} rules) and {@code prefix-editor.node-descriptions} (a
     *               node → description map) are read here, on top of the always-on {@link #BUILTIN_PROTECTED}.
     */
    public NodeCatalog(@NotNull ConfigFile config) {
        for (String entry : BUILTIN_PROTECTED) {
            addProtectedRule(entry);
        }
        for (String entry : config.raw().getStringList("prefix-editor.protected-nodes")) {
            addProtectedRule(entry);
        }
        var section = config.raw().getConfigurationSection("prefix-editor.node-descriptions");
        if (section != null) {
            // getValues(true) flattens nested YAML into dotted keys, so the natural nested form
            //   node-descriptions:
            //     euryalus:
            //       fly: "..."
            // reads back as the key "euryalus.fly".
            for (Map.Entry<String, Object> e : section.getValues(true).entrySet()) {
                if (e.getValue() instanceof String text && !text.isBlank()) {
                    this.descriptionOverrides.put(e.getKey().toLowerCase(Locale.ROOT), text);
                }
            }
        }
    }

    private void addProtectedRule(String rawEntry) {
        if (rawEntry == null) {
            return;
        }
        String entry = rawEntry.trim().toLowerCase(Locale.ROOT);
        if (entry.isEmpty() || entry.equals("*")) {
            // A bare "*" here would protect everything and silently disable the picker; ignore it —
            // wildcard *grants* are blocked elsewhere, and "protect all" is never a useful denylist entry.
            return;
        }
        if (entry.endsWith(".*")) {
            this.protectedPrefixes.add(entry.substring(0, entry.length() - 2));
        } else {
            this.protectedExact.add(entry);
        }
    }

    /** @return {@code true} if {@code node} is wildcard-shaped ({@code *} or {@code some.node.*}). */
    public static boolean isWildcardShape(@NotNull String node) {
        return node.equals("*") || node.endsWith(".*");
    }

    /**
     * @param node a concrete (already lower-cased) permission node
     * @return {@code true} if the node is on the protected denylist (built-in or configured) and must
     *         never be granted/revoked through the picker
     */
    public boolean isProtected(@NotNull String node) {
        if (this.protectedExact.contains(node)) {
            return true;
        }
        for (String base : this.protectedPrefixes) {
            if (node.equals(base) || node.startsWith(base + ".")) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param node a permission node
     * @return {@code true} if the node is structurally eligible to appear in the picker — concrete (not
     *         wildcard-shaped) and not protected. This is the node-shape half of the grant guard; the
     *         per-granter "do you hold it" half lives in {@link PrefixSession}.
     */
    public boolean isGrantableShape(@NotNull String node) {
        String n = node.toLowerCase(Locale.ROOT);
        return !isWildcardShape(n) && !isProtected(n);
    }

    /**
     * @param node a permission node
     * @return the plain-language description: the admin's config override if set, else the description
     *         the owning plugin registered via {@link Permission#getDescription()}, else {@code null}
     */
    @Nullable
    public String describe(@NotNull String node) {
        String n = node.toLowerCase(Locale.ROOT);
        String override = this.descriptionOverrides.get(n);
        if (override != null && !override.isBlank()) {
            return override;
        }
        Permission permission = Bukkit.getPluginManager().getPermission(n);
        if (permission != null) {
            String description = permission.getDescription();
            if (description != null && !description.isBlank()) {
                return description;
            }
        }
        return null;
    }

    /**
     * @return every server-registered permission node eligible to appear in the picker — concrete,
     *         not protected — lower-cased, de-duplicated and sorted. This is the candidate universe;
     *         {@link PrefixSession#grantableNodes} narrows it to what a given granter may actually hand out.
     */
    @NotNull
    public List<String> candidateNodes() {
        Set<String> sorted = new TreeSet<>();
        for (Permission permission : Bukkit.getPluginManager().getPermissions()) {
            String name = permission.getName().toLowerCase(Locale.ROOT);
            if (isWildcardShape(name) || isProtected(name)) {
                continue;
            }
            sorted.add(name);
        }
        return new ArrayList<>(sorted);
    }
}
