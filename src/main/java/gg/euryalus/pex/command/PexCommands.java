package gg.euryalus.pex.command;

import gg.euryalus.command.CommandContext;
import gg.euryalus.command.CommandSpec;
import gg.euryalus.pex.EuryalusPex;
import gg.euryalus.pex.importer.PexImporter;
import gg.euryalus.pex.model.Group;
import gg.euryalus.pex.model.Node;
import gg.euryalus.pex.model.User;
import gg.euryalus.pex.permission.PermissionManager;
import gg.euryalus.scheduler.Schedulers;
import gg.euryalus.text.Text;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * The {@code /pex} (aliases {@code /perm}, {@code /permissions}) administration command:
 * full group and user management with tab completion. Everything is gated behind
 * {@code euryaluspex.admin}.
 */
public final class PexCommands {

    private static final String PERMISSION = "euryaluspex.admin";
    private static final List<String> GROUP_ACTIONS =
            List.of("info", "create", "delete", "permission", "parent", "prefix", "suffix", "weight");
    private static final List<String> USER_ACTIONS =
            List.of("info", "group", "permission", "prefix", "suffix");

    private PexCommands() {
    }

    public static void register(EuryalusPex plugin) {
        plugin.commands().register(CommandSpec.create("pex")
                .description("EuryalusPex permission administration")
                .aliases("permissions", "perm")
                .permission(PERMISSION)
                .handler(c -> help(c))
                .subcommand(CommandSpec.create("group")
                        .description("Manage groups: /pex group <name> <action>")
                        .permission(PERMISSION)
                        .handler(c -> group(plugin, c))
                        .completer((sender, args) -> completeGroup(plugin, args))
                        .build())
                .subcommand(CommandSpec.create("user")
                        .description("Manage users: /pex user <player> <action>")
                        .permission(PERMISSION)
                        .handler(c -> user(plugin, c))
                        .completer((sender, args) -> completeUser(plugin, args))
                        .build())
                .subcommand(CommandSpec.create("listgroups")
                        .description("List every group")
                        .permission(PERMISSION)
                        .handler(c -> listGroups(plugin, c))
                        .build())
                .subcommand(CommandSpec.create("reload")
                        .description("Reload config and re-read data from storage")
                        .permission(PERMISSION)
                        .handler(c -> {
                            plugin.reloadAll();
                            c.reply("<green>EuryalusPex reloaded.");
                        })
                        .build())
                .subcommand(CommandSpec.create("info")
                        .description("Show plugin/storage status")
                        .permission(PERMISSION)
                        .handler(c -> info(plugin, c))
                        .build())
                .subcommand(CommandSpec.create("import")
                        .description("Import a PermissionsEx permissions.yml: /pex import [file]")
                        .permission(PERMISSION)
                        // Only one optional [file] arg; suggest the conventional name the resolver
                        // looks for by default. The handler falls back to auto-discovery when omitted.
                        .completer((sender, args) -> args.length <= 1 ? List.of("permissions.yml") : List.of())
                        .handler(c -> importPex(plugin, c))
                        .build())
                .build());
    }

    // ---- /pex (help) ------------------------------------------------------------

    private static void help(CommandContext c) {
        c.reply("<gold><bold>EuryalusPex</bold> <gray>— permission administration:");
        c.reply(" <yellow>/pex group <gray><name> <create|delete|info|permission|parent|prefix|suffix|weight>");
        c.reply(" <yellow>/pex user <gray><player> <info|group|permission|prefix|suffix>");
        c.reply(" <yellow>/pex listgroups <dark_gray>— list groups");
        c.reply(" <yellow>/pex info <dark_gray>— storage status");
        c.reply(" <yellow>/pex import <gray>[file] <dark_gray>— import a PEX permissions.yml");
        c.reply(" <yellow>/pex reload <dark_gray>— reload config & data");
    }

    // ---- /pex import ------------------------------------------------------------

    private static void importPex(EuryalusPex plugin, CommandContext c) {
        File source = resolveImportFile(plugin, c.args().length > 0 ? c.joinArgs(0) : null);
        if (source == null) {
            c.reply("<red>No PEX file found. Drop a <white>permissions.yml<red> in the EuryalusPex "
                    + "folder (or beside it in <white>plugins/PermissionsEx/<red>), or pass a path: "
                    + "<white>/pex import <file>");
            return;
        }
        c.reply("<yellow>Importing from <white><f><yellow>…", Text.placeholder("f", source.getPath()));
        Schedulers.async().run(() -> {
            try {
                PexImporter.Result result = PexImporter.importFrom(source, plugin.manager().storage());
                Schedulers.sync().run(() -> {
                    plugin.reloadAll(); // re-read groups from storage and recalculate online players
                    c.reply("<green>Imported <white><g><green> groups, <white><u><green> users "
                                    + "(<white><n><green> nodes) from PEX.",
                            Text.placeholder("g", result.groups()), Text.placeholder("u", result.users()),
                            Text.placeholder("n", result.nodes()));
                    for (String note : result.notes()) {
                        c.reply(" <dark_gray>› <gray><note>", Text.placeholder("note", note));
                    }
                    if (!Bukkit.getOnlinePlayers().isEmpty()) {
                        c.reply("<gray>Players already online should rejoin to pick up imported "
                                + "user-specific permissions.");
                    }
                });
            } catch (Exception e) {
                Schedulers.sync().run(() -> c.reply("<red>Import failed: <white><e>",
                        Text.placeholder("e", String.valueOf(e.getMessage()))));
                plugin.getSLF4JLogger().error("PEX import from {} failed", source, e);
            }
        });
    }

    /**
     * Resolves the file to import: an explicit path (absolute, or relative to the data folder) if
     * given, else {@code permissions.yml} in the data folder, else PEX's own
     * {@code plugins/PermissionsEx/permissions.yml} sibling folder. {@code null} if none exist.
     */
    private static File resolveImportFile(EuryalusPex plugin, String arg) {
        File dataFolder = plugin.getDataFolder();
        if (arg != null && !arg.isBlank()) {
            File given = new File(arg);
            return given.isAbsolute() ? given : new File(dataFolder, arg);
        }
        File local = new File(dataFolder, "permissions.yml");
        if (local.isFile()) {
            return local;
        }
        File sibling = new File(dataFolder.getParentFile(), "PermissionsEx/permissions.yml");
        return sibling.isFile() ? sibling : null;
    }

    private static void info(EuryalusPex plugin, CommandContext c) {
        PermissionManager m = plugin.manager();
        c.reply("<gold><bold>EuryalusPex</bold> <gray>status:");
        c.reply(" <gray>• Storage: <white><s>", Text.placeholder("s", plugin.storageDescription()));
        c.reply(" <gray>• Groups: <white><n>", Text.placeholder("n", m.groups().size()));
        c.reply(" <gray>• Default group: <white><g>", Text.placeholder("g", m.defaultGroupName()));
    }

    private static void listGroups(EuryalusPex plugin, CommandContext c) {
        var groups = plugin.manager().groups();
        c.reply("<gold>Groups <dark_gray>(<white><n><dark_gray>):", Text.placeholder("n", groups.size()));
        for (Group g : groups) {
            c.reply(" <dark_gray>› <aqua><name> <gray>(weight <white><w><gray>)"
                            + (g.isDefault() ? " <green>[default]" : ""),
                    Text.placeholder("name", g.name()), Text.placeholder("w", g.weight()));
        }
    }

    // ---- /pex group ... ---------------------------------------------------------

    private static void group(EuryalusPex plugin, CommandContext c) {
        PermissionManager m = plugin.manager();
        String[] a = c.args();
        if (a.length < 1) {
            c.reply("<red>Usage: /pex group <name> <action>");
            return;
        }
        String name = a[0];
        String action = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "info";

        switch (action) {
            case "create" -> {
                if (m.group(name) != null) {
                    c.reply("<red>Group <white><g><red> already exists.", Text.placeholder("g", name));
                    return;
                }
                m.createGroup(name);
                c.reply("<green>Created group <white><g><green>.", Text.placeholder("g", name));
            }
            case "delete" -> {
                if (m.deleteGroup(name)) {
                    c.reply("<green>Deleted group <white><g><green>.", Text.placeholder("g", name));
                } else {
                    c.reply("<red>Couldn't delete <white><g><red> (missing, or it's the default group).",
                            Text.placeholder("g", name));
                }
            }
            default -> {
                Group group = m.group(name);
                if (group == null) {
                    c.reply("<red>No such group: <white><g>", Text.placeholder("g", name));
                    return;
                }
                groupAction(plugin, c, group, action, a);
            }
        }
    }

    private static void groupAction(EuryalusPex plugin, CommandContext c, Group group, String action, String[] a) {
        PermissionManager m = plugin.manager();
        switch (action) {
            case "info" -> groupInfo(c, group);
            case "permission", "perm" -> {
                String sub = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "";
                if (sub.equals("set") && a.length > 3) {
                    boolean value = parseBool(arg(a, 4, "true"));
                    String world = arg(a, 5, null);
                    group.setNode(new Node(a[3], value, world, 0L));
                    m.persistAndRecalc(group);
                    c.reply("<green>Set <white><n><green>=<white><v><green> on <white><g><green>.",
                            Text.placeholder("n", a[3]), Text.placeholder("v", value),
                            Text.placeholder("g", group.name()));
                } else if (sub.equals("unset") && a.length > 3) {
                    group.removeNode(a[3], arg(a, 4, null));
                    m.persistAndRecalc(group);
                    c.reply("<green>Unset <white><n><green> on <white><g><green>.",
                            Text.placeholder("n", a[3]), Text.placeholder("g", group.name()));
                } else {
                    c.reply("<red>Usage: /pex group <g> permission <set|unset> <node> [value] [world]",
                            Text.placeholder("g", group.name()));
                }
            }
            case "parent" -> {
                String sub = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "";
                if (!sub.equals("add") && !sub.equals("remove") || a.length < 4) {
                    c.reply("<red>Usage: /pex group <g> parent <add|remove> <parent>",
                            Text.placeholder("g", group.name()));
                    return;
                }
                if (sub.equals("add")) {
                    if (m.group(a[3]) == null) {
                        c.reply("<red>No such parent group: <white><p>", Text.placeholder("p", a[3]));
                        return;
                    }
                    group.addParent(a[3]);
                } else {
                    group.removeParent(a[3]);
                }
                m.persistAndRecalc(group);
                c.reply("<green>Updated parents of <white><g><green>.", Text.placeholder("g", group.name()));
            }
            case "prefix", "suffix" -> {
                String value = a.length > 2 && a[2].equalsIgnoreCase("clear") ? null : c.joinArgs(2);
                if (value != null && value.isEmpty()) {
                    c.reply("<red>Usage: /pex group <g> " + action + " <value...|clear>",
                            Text.placeholder("g", group.name()));
                    return;
                }
                if (action.equals("prefix")) {
                    group.prefix(value);
                } else {
                    group.suffix(value);
                }
                m.persistAndRecalc(group);
                c.reply("<green>Updated <white><a><green> of <white><g><green>.",
                        Text.placeholder("a", action), Text.placeholder("g", group.name()));
            }
            case "weight" -> {
                try {
                    group.weight(Integer.parseInt(a[2]));
                } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
                    c.reply("<red>Usage: /pex group <g> weight <number>",
                            Text.placeholder("g", group.name()));
                    return;
                }
                m.persistAndRecalc(group);
                c.reply("<green>Set weight of <white><g><green> to <white><w><green>.",
                        Text.placeholder("g", group.name()), Text.placeholder("w", group.weight()));
            }
            default -> c.reply("<red>Unknown group action: <white><a>", Text.placeholder("a", action));
        }
    }

    private static void groupInfo(CommandContext c, Group group) {
        c.reply("<gold><bold>Group <white><g></bold>", Text.placeholder("g", group.name()));
        c.reply(" <gray>weight <white><w> <dark_gray>| <gray>default <white><d>",
                Text.placeholder("w", group.weight()), Text.placeholder("d", group.isDefault()));
        c.reply(" <gray>prefix <white><p> <dark_gray>| <gray>suffix <white><s>",
                Text.placeholder("p", String.valueOf(group.prefix())),
                Text.placeholder("s", String.valueOf(group.suffix())));
        c.reply(" <gray>parents: <white><p>", Text.placeholder("p",
                group.parents().isEmpty() ? "(none)" : String.join(", ", group.parents())));
        replyNodes(c, group.nodes());
    }

    // ---- /pex user ... ----------------------------------------------------------

    private static void user(EuryalusPex plugin, CommandContext c) {
        PermissionManager m = plugin.manager();
        String[] a = c.args();
        if (a.length < 1) {
            c.reply("<red>Usage: /pex user <player> <action>");
            return;
        }
        Target target = resolveTarget(a[0]);
        if (target == null) {
            c.reply("<red>Player not found (never seen on this server): <white><p>",
                    Text.placeholder("p", a[0]));
            return;
        }
        String action = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "info";

        switch (action) {
            case "info" -> m.viewUser(target.uuid(), target.name(), u -> userInfo(plugin, c, target, u));
            case "group" -> {
                String sub = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "";
                if (a.length < 4 || !(sub.equals("add") || sub.equals("remove") || sub.equals("set"))) {
                    c.reply("<red>Usage: /pex user <p> group <add|remove|set> <group>",
                            Text.placeholder("p", target.name()));
                    return;
                }
                if (m.group(a[3]) == null) {
                    c.reply("<red>No such group: <white><g>", Text.placeholder("g", a[3]));
                    return;
                }
                String groupName = a[3];
                m.editUser(target.uuid(), target.name(), u -> {
                    // F3 edge: a manual group edit while a temp grant is active means the admin is
                    // taking explicit control. Clear the grant (keeping the parents the admin is now
                    // setting) rather than leaving a stale restore target that would later overwrite
                    // this edit. Superseding is the safe, least-surprising behaviour.
                    if (u.clearTempGrant()) {
                        plugin.getSLF4JLogger().info(
                                "Cleared active temp grant on {} due to manual '/pex user group {}' edit.",
                                target.uuid(), sub);
                    }
                    switch (sub) {
                        case "add" -> u.addParent(groupName);
                        case "remove" -> u.removeParent(groupName);
                        case "set" -> {
                            u.parents().clear();
                            u.addParent(groupName);
                            u.primaryGroup(groupName.toLowerCase(Locale.ROOT));
                        }
                        default -> { }
                    }
                }, () -> c.reply("<green>Updated groups of <white><p><green>.",
                        Text.placeholder("p", target.name())));
            }
            case "permission", "perm" -> {
                String sub = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "";
                if (sub.equals("set") && a.length > 3) {
                    boolean value = parseBool(arg(a, 4, "true"));
                    String world = arg(a, 5, null);
                    String node = a[3];
                    m.editUser(target.uuid(), target.name(),
                            u -> u.setNode(new Node(node, value, world, 0L)),
                            () -> c.reply("<green>Set <white><n><green>=<white><v><green> on <white><p><green>.",
                                    Text.placeholder("n", node), Text.placeholder("v", value),
                                    Text.placeholder("p", target.name())));
                } else if (sub.equals("unset") && a.length > 3) {
                    String node = a[3];
                    String world = arg(a, 4, null);
                    m.editUser(target.uuid(), target.name(),
                            u -> u.removeNode(node, world),
                            () -> c.reply("<green>Unset <white><n><green> on <white><p><green>.",
                                    Text.placeholder("n", node), Text.placeholder("p", target.name())));
                } else {
                    c.reply("<red>Usage: /pex user <p> permission <set|unset> <node> [value] [world]",
                            Text.placeholder("p", target.name()));
                }
            }
            case "prefix", "suffix" -> {
                String value = a.length > 2 && a[2].equalsIgnoreCase("clear") ? null : c.joinArgs(2);
                if (value != null && value.isEmpty()) {
                    c.reply("<red>Usage: /pex user <p> " + action + " <value...|clear>",
                            Text.placeholder("p", target.name()));
                    return;
                }
                m.editUser(target.uuid(), target.name(), u -> {
                    if (action.equals("prefix")) {
                        u.prefix(value);
                    } else {
                        u.suffix(value);
                    }
                }, () -> c.reply("<green>Updated <white><a><green> of <white><p><green>.",
                        Text.placeholder("a", action), Text.placeholder("p", target.name())));
            }
            default -> c.reply("<red>Unknown user action: <white><a>", Text.placeholder("a", action));
        }
    }

    private static void userInfo(EuryalusPex plugin, CommandContext c, Target target, User u) {
        c.reply("<gold><bold>User <white><p></bold> <dark_gray>(<gray><id><dark_gray>)",
                Text.placeholder("p", target.name()), Text.placeholder("id", target.uuid()));
        c.reply(" <gray>groups: <white><g>", Text.placeholder("g",
                u.parents().isEmpty() ? "(" + plugin.manager().defaultGroupName() + ")"
                        : String.join(", ", u.parents())));
        c.reply(" <gray>prefix <white><p> <dark_gray>| <gray>suffix <white><s>",
                Text.placeholder("p", String.valueOf(u.prefix())),
                Text.placeholder("s", String.valueOf(u.suffix())));
        replyNodes(c, u.nodes());
    }

    // ---- shared helpers ---------------------------------------------------------

    private static void replyNodes(CommandContext c, List<Node> nodes) {
        if (nodes.isEmpty()) {
            c.reply(" <gray>permissions: <dark_gray>(none)");
            return;
        }
        c.reply(" <gray>permissions <dark_gray>(<white><n><dark_gray>):", Text.placeholder("n", nodes.size()));
        long now = System.currentTimeMillis();
        for (Node node : nodes) {
            String world = node.world() == null ? "" : " <dark_gray>@<gray>" + node.world();
            String temp = node.isExpired(now) ? " <red>(expired)" : node.isTemporary() ? " <yellow>(temp)" : "";
            c.reply("   <dark_gray>› " + (node.value() ? "<green>+" : "<red>-") + "<white><n>" + world + temp,
                    Text.placeholder("n", node.permission()));
        }
    }

    static Target resolveTarget(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return new Target(online.getUniqueId(), online.getName());
        }
        OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(name);
        if (cached == null) {
            return null;
        }
        return new Target(cached.getUniqueId(), cached.getName() != null ? cached.getName() : name);
    }

    private static boolean parseBool(String raw) {
        String v = raw.toLowerCase(Locale.ROOT);
        return !(v.equals("false") || v.equals("off") || v.equals("no") || v.equals("deny") || v.equals("0"));
    }

    private static String arg(String[] a, int index, String def) {
        return index < a.length ? a[index] : def;
    }

    // ---- tab completion ---------------------------------------------------------

    private static List<String> completeGroup(EuryalusPex plugin, String[] args) {
        int n = args.length;
        if (n <= 1) {
            return groupNames(plugin);
        }
        if (n == 2) {
            return GROUP_ACTIONS;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        return switch (action) {
            case "permission", "perm" -> completePermissionArgs(args);
            case "parent" -> {
                if (n == 3) {
                    yield List.of("add", "remove");
                }
                yield n == 4 ? groupNames(plugin) : List.of();
            }
            case "prefix", "suffix" -> n == 3 ? List.of("clear") : List.of();
            default -> List.of();
        };
    }

    private static List<String> completeUser(EuryalusPex plugin, String[] args) {
        int n = args.length;
        if (n <= 1) {
            return onlinePlayers();
        }
        if (n == 2) {
            return USER_ACTIONS;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        return switch (action) {
            case "group" -> {
                if (n == 3) {
                    yield List.of("add", "remove", "set");
                }
                yield n == 4 ? groupNames(plugin) : List.of();
            }
            case "permission", "perm" -> completePermissionArgs(args);
            case "prefix", "suffix" -> n == 3 ? List.of("clear") : List.of();
            default -> List.of();
        };
    }

    /**
     * Completion for the shared {@code permission <set|unset> <node> [value] [world]} tail used by
     * both {@code group} and {@code user}. Token layout (1-based action at index 1): index 2 =
     * set/unset, index 3 = the node, index 4 = value (set only).
     *
     * <p>Permission nodes are free-form strings — any plugin may check a node it never formally
     * registers — so this can never be an exhaustive list. We suggest the server's
     * <em>registered</em> permissions as a best-effort convenience (the same population the F4
     * prefix-editor's node picker draws from); the handler still accepts and validates whatever is
     * typed, so an unregistered node is not blocked.</p>
     */
    private static List<String> completePermissionArgs(String[] args) {
        int n = args.length;
        if (n == 3) {
            return List.of("set", "unset");
        }
        if (n == 4) {
            return registeredPermissionNodes();
        }
        // value slot only applies to `set`; `unset`'s 5th token is an optional world we don't enumerate.
        return (n == 5 && args[2].equalsIgnoreCase("set")) ? List.of("true", "false") : List.of();
    }

    private static List<String> registeredPermissionNodes() {
        List<String> nodes = new ArrayList<>();
        for (org.bukkit.permissions.Permission perm : Bukkit.getPluginManager().getPermissions()) {
            nodes.add(perm.getName());
        }
        nodes.sort(String::compareTo);
        return nodes;
    }

    private static List<String> groupNames(EuryalusPex plugin) {
        List<String> names = new ArrayList<>();
        for (Group g : plugin.manager().groups()) {
            names.add(g.name());
        }
        names.sort(String::compareTo);
        return names;
    }

    static List<String> onlinePlayers() {
        List<String> names = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            names.add(p.getName());
        }
        return names;
    }

    /** A resolved permission target: a known UUID and the best-known name for messages. */
    record Target(UUID uuid, String name) {
    }
}
