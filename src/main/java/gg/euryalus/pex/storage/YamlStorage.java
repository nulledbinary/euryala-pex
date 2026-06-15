package gg.euryalus.pex.storage;

import gg.euryalus.pex.model.Group;
import gg.euryalus.pex.model.Node;
import gg.euryalus.pex.model.TempGrant;
import gg.euryalus.pex.model.User;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Flat-file backend: one YAML document per holder under the plugin's data folder
 * ({@code groups/<name>.yml}, {@code users/<uuid>.yml}). This is the default store, mirroring
 * how PermissionsEx ships file-first and treats SQL as opt-in — no database required to run.
 *
 * <p>Per-holder files (rather than one monolithic {@code permissions.yml}) keep each save isolated:
 * editing one user never rewrites another's data, so concurrent async writes can't clobber one
 * another. Every write goes to a temp file in the same directory and is then
 * {@linkplain StandardCopyOption#ATOMIC_MOVE atomically moved} into place, so a crash mid-write can
 * never leave a half-written (and therefore unreadable, or duplicated) file — a reader sees either
 * the old document or the new one, never a torn one.</p>
 *
 * <p>Nodes are written compactly when they are global and permanent ({@code perm} to grant,
 * {@code -perm} to deny, exactly like PEX) and as a map ({@code permission}/{@code value}/
 * {@code world}/{@code expiry}) only when they carry a world scope or an expiry. Both forms are
 * accepted on read, so files stay hand-editable.</p>
 */
public final class YamlStorage implements PexStorage {

    /** Characters allowed verbatim in a holder file name; anything else is replaced with {@code _}. */
    private static final Pattern UNSAFE_FILENAME = Pattern.compile("[^a-z0-9._-]");

    private final File groupsDir;
    private final File usersDir;

    /**
     * @param dataFolder the plugin's data folder; {@code groups/} and {@code users/} live beneath it
     */
    public YamlStorage(@NotNull File dataFolder) {
        this.groupsDir = new File(dataFolder, "groups");
        this.usersDir = new File(dataFolder, "users");
    }

    @Override
    public void init() throws IOException {
        for (File dir : new File[]{this.groupsDir, this.usersDir}) {
            if (!dir.isDirectory() && !dir.mkdirs()) {
                throw new IOException("Could not create storage directory " + dir);
            }
        }
    }

    @NotNull
    @Override
    public List<Group> loadGroups() {
        List<Group> groups = new ArrayList<>();
        File[] files = this.groupsDir.listFiles((d, name) -> name.endsWith(".yml"));
        if (files == null) {
            return groups;
        }
        for (File file : files) {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
            // Prefer the stored name; fall back to the file stem so a hand-named file still loads.
            String name = yaml.getString("name", file.getName().substring(0, file.getName().length() - 4));
            Group group = new Group(name);
            group.displayName(yaml.getString("display-name"));
            group.prefix(yaml.getString("prefix"));
            group.suffix(yaml.getString("suffix"));
            group.weight(yaml.getInt("weight", 0));
            group.setDefault(yaml.getBoolean("default", false));
            for (String parent : yaml.getStringList("parents")) {
                group.addParent(parent);
            }
            readNodes(yaml.getList("permissions"), group.nodes());
            groups.add(group);
        }
        return groups;
    }

    @NotNull
    @Override
    public User loadUser(@NotNull UUID uuid) {
        User user = new User(uuid);
        File file = userFile(uuid);
        if (!file.isFile()) {
            return user;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        user.username(yaml.getString("username"));
        user.primaryGroup(yaml.getString("primary-group"));
        user.prefix(yaml.getString("prefix"));
        user.suffix(yaml.getString("suffix"));
        for (String group : yaml.getStringList("groups")) {
            user.addParent(group);
        }
        readNodes(yaml.getList("permissions"), user.nodes());
        // Rehydrate the temp-grant block AFTER parents, since it carries its own independent state
        // (the suspended baseline lives inside it, not in `groups`). The manager unwinds an expired
        // grant on load before the user is used.
        readTempGrant(yaml, user);
        return user;
    }

    /** Reads the optional {@code temp-grant} block into the user, if present and well-formed. */
    private static void readTempGrant(@NotNull YamlConfiguration yaml, @NotNull User user) {
        if (!yaml.isConfigurationSection("temp-grant")) {
            return;
        }
        var section = yaml.getConfigurationSection("temp-grant");
        if (section == null) {
            return;
        }
        String rank = section.getString("rank");
        if (rank == null || rank.isBlank()) {
            return; // a grant with no rank is meaningless; ignore it rather than corrupt state
        }
        long expiry = section.getLong("expiry", 0L);
        List<String> restore = section.getStringList("restore");
        UUID grantedBy = null;
        String granted = section.getString("granted-by");
        if (granted != null && !granted.isBlank()) {
            try {
                grantedBy = UUID.fromString(granted);
            } catch (IllegalArgumentException ignored) {
                // Malformed granter UUID is non-fatal: keep the grant (the privilege lifecycle is
                // what matters), just drop the unreadable audit field.
            }
        }
        user.tempGrant(new TempGrant(rank, expiry, restore, grantedBy));
    }

    @Override
    public void saveGroup(@NotNull Group group) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("name", group.name());
        yaml.set("display-name", group.displayName());
        yaml.set("prefix", group.prefix());
        yaml.set("suffix", group.suffix());
        yaml.set("weight", group.weight());
        yaml.set("default", group.isDefault());
        yaml.set("parents", new ArrayList<>(group.parents()));
        yaml.set("permissions", writeNodes(group.nodes()));
        writeAtomically(groupFile(group.name()), yaml);
    }

    @Override
    public void deleteGroup(@NotNull String name) throws IOException {
        Files.deleteIfExists(groupFile(name.toLowerCase(Locale.ROOT)).toPath());
    }

    @Override
    public void saveUser(@NotNull User user) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("uuid", user.uuid().toString());
        yaml.set("username", user.username());
        yaml.set("primary-group", user.primaryGroup());
        yaml.set("prefix", user.prefix());
        yaml.set("suffix", user.suffix());
        yaml.set("groups", new ArrayList<>(user.parents()));
        yaml.set("permissions", writeNodes(user.nodes()));
        writeTempGrant(yaml, user.tempGrant());
        // One write, one atomic move (below): a crash mid-grant leaves either the full new state
        // (parents=[rank] + temp-grant block) or the full old state — never a torn half that could
        // strand a player with a rank that has no recorded baseline to restore.
        writeAtomically(userFile(user.uuid()), yaml);
    }

    /**
     * Writes the {@code temp-grant} block, or clears it when {@code grant} is {@code null}. Setting
     * the key to {@code null} removes the whole section, so a restored user's file shows no block.
     */
    private static void writeTempGrant(@NotNull YamlConfiguration yaml, @Nullable TempGrant grant) {
        if (grant == null) {
            yaml.set("temp-grant", null);
            return;
        }
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("rank", grant.rank());
        block.put("expiry", grant.expiry());
        block.put("restore", new ArrayList<>(grant.restore()));
        if (grant.grantedBy() != null) {
            block.put("granted-by", grant.grantedBy().toString());
        }
        yaml.set("temp-grant", block);
    }

    @Override
    public void close() {
        // Nothing to release: every operation opens and closes its own file.
    }

    // ---- node (de)serialisation -------------------------------------------------

    /** Parses a stored {@code permissions} list (mixed String/Map entries) into {@code out}. */
    private static void readNodes(@Nullable List<?> raw, @NotNull List<Node> out) {
        if (raw == null) {
            return;
        }
        for (Object entry : raw) {
            Node node = readNode(entry);
            if (node != null) {
                out.add(node);
            }
        }
    }

    @Nullable
    private static Node readNode(@Nullable Object entry) {
        if (entry instanceof String s) {
            if (s.isBlank()) {
                return null;
            }
            boolean value = !s.startsWith("-");
            String permission = value ? s : s.substring(1);
            return new Node(permission, value, null, 0L);
        }
        if (entry instanceof Map<?, ?> map) {
            Object permission = map.get("permission");
            if (permission == null) {
                return null;
            }
            return new Node(
                    permission.toString(),
                    asBoolean(map.get("value"), true),
                    asString(map.get("world")),
                    asLong(map.get("expiry")));
        }
        return null;
    }

    /**
     * @return the {@code permissions} list to persist: a bare/negated String for global permanent
     *         nodes, or a map for nodes carrying a world scope or expiry
     */
    @NotNull
    private static List<Object> writeNodes(@NotNull List<Node> nodes) {
        List<Object> out = new ArrayList<>(nodes.size());
        for (Node node : nodes) {
            // Compact form only when it round-trips unambiguously: a global, permanent node whose
            // permission can't be mistaken for a negation (i.e. doesn't itself start with '-').
            if (node.world() == null && node.expiry() == 0L && !node.permission().startsWith("-")) {
                out.add(node.value() ? node.permission() : "-" + node.permission());
                continue;
            }
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("permission", node.permission());
            map.put("value", node.value());
            if (node.world() != null) {
                map.put("world", node.world());
            }
            if (node.expiry() != 0L) {
                map.put("expiry", node.expiry());
            }
            out.add(map);
        }
        return out;
    }

    // ---- file helpers -----------------------------------------------------------

    private File groupFile(String name) {
        return new File(this.groupsDir, safe(name) + ".yml");
    }

    private File userFile(UUID uuid) {
        return new File(this.usersDir, uuid + ".yml");
    }

    /** Writes via a temp file + atomic rename so a reader never observes a partial document. */
    private static void writeAtomically(File target, YamlConfiguration yaml) throws IOException {
        Path dir = target.toPath().getParent();
        Path tmp = Files.createTempFile(dir, target.getName() + ".", ".tmp");
        try {
            Files.writeString(tmp, yaml.saveToString(), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                // Some filesystems (e.g. certain bind mounts) reject atomic moves; fall back.
                Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Keeps a holder name from escaping its directory or colliding with path syntax. */
    private static String safe(String name) {
        return UNSAFE_FILENAME.matcher(name.toLowerCase(Locale.ROOT)).replaceAll("_");
    }

    private static boolean asBoolean(@Nullable Object value, boolean def) {
        if (value instanceof Boolean b) {
            return b;
        }
        return value == null ? def : Boolean.parseBoolean(value.toString());
    }

    @Nullable
    private static String asString(@Nullable Object value) {
        return value == null ? null : value.toString();
    }

    private static long asLong(@Nullable Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return value == null ? 0L : Long.parseLong(value.toString());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
