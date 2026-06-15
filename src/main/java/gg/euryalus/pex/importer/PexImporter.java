package gg.euryalus.pex.importer;

import gg.euryalus.pex.model.Group;
import gg.euryalus.pex.model.Node;
import gg.euryalus.pex.model.User;
import gg.euryalus.pex.storage.PexStorage;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * One-shot importer for a classic PermissionsEx {@code permissions.yml}, the file PEX writes when
 * (as is its default) no SQL backend is configured. Reads the well-known PEX layout —
 *
 * <pre>{@code
 * groups:
 *   admin:
 *     permissions: ['*']
 *     inheritance: [moderator]
 *     options: { prefix: '&c[Admin] ', rank: '1', default: false }
 *     worlds:
 *       world_nether: { permissions: [some.world.perm] }
 * users:
 *   <uuid-or-name>:
 *     permissions: [essentials.fly, -essentials.tp]
 *     group: [admin]
 *     options: { name: Notch, prefix: '&a' }
 * }</pre>
 *
 * <p>— and writes the resulting {@link Group}s and {@link User}s through any active
 * {@link PexStorage}, so a server can move off PEX without retyping its permission tree. The
 * importer never mutates the source file; it only reads.</p>
 *
 * <p>Faithful-but-lossy mappings (each surfaced in the {@link Result#notes()}):</p>
 * <ul>
 *   <li>PEX {@code rank} (lower = more powerful) becomes EuryalusPex {@code weight} as
 *       {@code weight = -rank}, preserving relative ordering. An explicit {@code weight} option,
 *       if present, is used verbatim instead.</li>
 *   <li>User keys that are player names rather than UUIDs are converted to the deterministic
 *       offline-mode UUID ({@code OfflinePlayer:<name>}). Correct for offline/proxied networks;
 *       on a premium server such entries should be keyed by real UUID in the source file.</li>
 *   <li>Per-world group prefixes/suffixes and {@code worlds:} inheritance have no equivalent in the
 *       model and are skipped (per-world <em>permissions</em> are imported in full).</li>
 *   <li>Template references ({@code #some.template}) are not real permissions and are skipped.</li>
 * </ul>
 */
public final class PexImporter {

    private PexImporter() {
    }

    /** Outcome of an import: what landed, and any lossy/odd things worth telling the admin. */
    public record Result(int groups, int users, int nodes, @NotNull List<String> notes) {
    }

    /**
     * Parses {@code source} and persists everything it finds through {@code storage}.
     *
     * <p>Blocking and I/O-heavy — run it off the main thread. Each holder is saved independently,
     * so a failure on one is reported (via the returned notes / a thrown exception) without
     * silently dropping the rest.</p>
     *
     * @param source  the PEX {@code permissions.yml} to read
     * @param storage the backend to write the imported model into
     * @return a {@link Result} summarising the import
     * @throws Exception if the file can't be read or a save fails irrecoverably
     */
    @NotNull
    public static Result importFrom(@NotNull File source, @NotNull PexStorage storage) throws Exception {
        if (!source.isFile()) {
            throw new java.io.FileNotFoundException("PEX file not found: " + source);
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(source); // throws on malformed YAML rather than silently yielding an empty doc

        List<String> notes = new ArrayList<>();
        int[] counts = {0, 0, 0}; // groups, users, nodes

        importGroups(yaml.getConfigurationSection("groups"), storage, notes, counts);
        importUsers(yaml.getConfigurationSection("users"), storage, notes, counts);

        if (yaml.isConfigurationSection("worlds")) {
            notes.add("Skipped 'worlds:' inheritance — per-world world inheritance has no model equivalent.");
        }
        return new Result(counts[0], counts[1], counts[2], notes);
    }

    // ---- groups -----------------------------------------------------------------

    private static void importGroups(@Nullable ConfigurationSection section, PexStorage storage,
                                     List<String> notes, int[] counts) throws Exception {
        if (section == null) {
            return;
        }
        for (String name : section.getKeys(false)) {
            ConfigurationSection node = section.getConfigurationSection(name);
            if (node == null) {
                continue;
            }
            Group group = new Group(name);

            for (String parent : node.getStringList("inheritance")) {
                group.addParent(parent);
            }
            counts[2] += readPermissions(node.getList("permissions"), null, group.nodes(), notes, name);
            counts[2] += readWorldPermissions(node.getConfigurationSection("worlds"), group.nodes(), notes, name);

            ConfigurationSection options = node.getConfigurationSection("options");
            if (options != null) {
                group.prefix(emptyToNull(options.getString("prefix")));
                group.suffix(emptyToNull(options.getString("suffix")));
                group.setDefault(optionBool(options, "default"));
                group.weight(weightFrom(options));
            }

            storage.saveGroup(group);
            counts[0]++;
        }
    }

    /** PEX 'weight' wins if present; otherwise 'rank' (lower = stronger) maps to {@code -rank}. */
    private static int weightFrom(ConfigurationSection options) {
        if (options.contains("weight")) {
            return optionInt(options, "weight");
        }
        if (options.contains("rank")) {
            return -optionInt(options, "rank");
        }
        return 0;
    }

    /**
     * Reads an integer option that PEX commonly stores as a <em>quoted string</em>
     * (e.g. {@code rank: '1'}). Bukkit's {@code getInt} returns the default for string values, so
     * the raw object is coerced here instead. Non-numeric or absent values yield {@code 0}.
     */
    private static int optionInt(ConfigurationSection options, String key) {
        Object raw = options.get(key);
        if (raw instanceof Number n) {
            return n.intValue();
        }
        try {
            return raw == null ? 0 : Integer.parseInt(raw.toString().trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Reads a boolean option, tolerating the string form ({@code 'true'}) some PEX configs use. */
    private static boolean optionBool(ConfigurationSection options, String key) {
        Object raw = options.get(key);
        if (raw instanceof Boolean b) {
            return b;
        }
        return raw != null && Boolean.parseBoolean(raw.toString().trim());
    }

    // ---- users ------------------------------------------------------------------

    private static void importUsers(@Nullable ConfigurationSection section, PexStorage storage,
                                    List<String> notes, int[] counts) throws Exception {
        if (section == null) {
            return;
        }
        for (String key : section.getKeys(false)) {
            ConfigurationSection node = section.getConfigurationSection(key);
            if (node == null) {
                continue;
            }
            ConfigurationSection options = node.getConfigurationSection("options");
            String name = options != null ? options.getString("name") : null;

            UUID uuid = parseUuid(key);
            if (uuid == null) {
                String resolved = name != null ? name : key;
                uuid = offlineUuid(resolved);
                if (name == null) {
                    name = key;
                }
                notes.add("User '" + key + "' had no UUID; imported as offline UUID " + uuid + ".");
            }

            User user = new User(uuid);
            user.username(name);

            List<String> groups = node.isList("group") ? node.getStringList("group")
                    : node.isString("group") ? List.of(node.getString("group", "")) : List.of();
            for (String group : groups) {
                if (!group.isBlank()) {
                    user.addParent(group);
                }
            }
            if (!groups.isEmpty() && !groups.get(0).isBlank()) {
                user.primaryGroup(groups.get(0).toLowerCase(Locale.ROOT));
            }

            if (options != null) {
                user.prefix(emptyToNull(options.getString("prefix")));
                user.suffix(emptyToNull(options.getString("suffix")));
            }
            counts[2] += readPermissions(node.getList("permissions"), null, user.nodes(), notes, key);
            counts[2] += readWorldPermissions(node.getConfigurationSection("worlds"), user.nodes(), notes, key);

            storage.saveUser(user);
            counts[1]++;
        }
    }

    // ---- permission parsing -----------------------------------------------------

    /** Walks each {@code worlds.<world>.permissions} list, scoping every node to that world. */
    private static int readWorldPermissions(@Nullable ConfigurationSection worlds, List<Node> out,
                                            List<String> notes, String holder) {
        if (worlds == null) {
            return 0;
        }
        int added = 0;
        for (String world : worlds.getKeys(false)) {
            ConfigurationSection w = worlds.getConfigurationSection(world);
            if (w == null) {
                continue;
            }
            added += readPermissions(w.getList("permissions"), world, out, notes, holder + "@" + world);
            ConfigurationSection wOpts = w.getConfigurationSection("options");
            if (wOpts != null && (wOpts.contains("prefix") || wOpts.contains("suffix"))) {
                notes.add("Dropped per-world prefix/suffix for '" + holder + "' in world '" + world
                        + "' — the model has no per-world meta.");
            }
        }
        return added;
    }

    /**
     * Converts a PEX permission list into nodes appended to {@code out}.
     *
     * <p>A leading {@code -} denotes a negation; {@code #}-prefixed template references are skipped.</p>
     *
     * @param world the world to scope every node to, or {@code null} for global
     * @return how many nodes were added
     */
    private static int readPermissions(@Nullable List<?> raw, @Nullable String world, List<Node> out,
                                       List<String> notes, String holder) {
        if (raw == null) {
            return 0;
        }
        int added = 0;
        for (Object entry : raw) {
            if (entry == null) {
                continue;
            }
            String perm = entry.toString().trim();
            if (perm.isEmpty()) {
                continue;
            }
            if (perm.startsWith("#")) {
                notes.add("Skipped template reference '" + perm + "' on '" + holder + "'.");
                continue;
            }
            boolean value = !perm.startsWith("-");
            if (!value) {
                perm = perm.substring(1);
            }
            if (perm.isEmpty()) {
                continue;
            }
            out.add(new Node(perm, value, world, 0L));
            added++;
        }
        return added;
    }

    // ---- small helpers ----------------------------------------------------------

    @Nullable
    private static UUID parseUuid(String key) {
        try {
            return UUID.fromString(key);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The deterministic offline-mode UUID Bukkit assigns a name, matching offline/proxied servers. */
    private static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    @Nullable
    private static String emptyToNull(@Nullable String value) {
        return value == null || value.isEmpty() ? null : value;
    }
}
