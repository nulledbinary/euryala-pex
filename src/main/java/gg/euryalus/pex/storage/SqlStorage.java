package gg.euryalus.pex.storage;

import gg.euryalus.pex.model.Group;
import gg.euryalus.pex.model.Node;
import gg.euryalus.pex.model.User;
import gg.euryalus.storage.ConnectionPool;
import org.jetbrains.annotations.NotNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * MySQL / MariaDB backend, pooled by the core's {@link ConnectionPool}. Holders are persisted by
 * full rewrite inside a transaction (delete-then-insert their rows) — simplest correct strategy
 * for a dataset this small, and immune to drift between the model and the database.
 *
 * <p>Worlds are stored as the empty string for "global" (the column is {@code NOT NULL}); the
 * {@link Node} constructor maps that back to {@code null} on read.</p>
 */
public final class SqlStorage implements PexStorage {

    private final StorageCredentials credentials;
    private final String p; // table-name prefix
    private ConnectionPool pool;

    public SqlStorage(@NotNull StorageCredentials credentials) {
        this.credentials = credentials;
        this.p = credentials.tablePrefix();
    }

    @Override
    public void init() throws SQLException {
        // The pool (and the JDBC driver it loads reflectively) both come from the core.
        this.pool = new ConnectionPool(this.credentials.poolSettings());
        createSchema();
    }

    private void createSchema() throws SQLException {
        String[] ddl = {
                "CREATE TABLE IF NOT EXISTS " + table("groups") + " ("
                        + "name VARCHAR(64) NOT NULL PRIMARY KEY,"
                        + "display_name VARCHAR(64) NULL,"
                        + "prefix VARCHAR(255) NULL,"
                        + "suffix VARCHAR(255) NULL,"
                        + "weight INT NOT NULL DEFAULT 0,"
                        + "is_default TINYINT(1) NOT NULL DEFAULT 0)",
                "CREATE TABLE IF NOT EXISTS " + table("group_parents") + " ("
                        + "child VARCHAR(64) NOT NULL,"
                        + "parent VARCHAR(64) NOT NULL,"
                        + "PRIMARY KEY (child, parent))",
                "CREATE TABLE IF NOT EXISTS " + table("group_permissions") + " ("
                        + "holder VARCHAR(64) NOT NULL,"
                        + "permission VARCHAR(255) NOT NULL,"
                        + "value TINYINT(1) NOT NULL DEFAULT 1,"
                        + "world VARCHAR(64) NOT NULL DEFAULT '',"
                        + "expiry BIGINT NOT NULL DEFAULT 0,"
                        + "PRIMARY KEY (holder, permission, world))",
                "CREATE TABLE IF NOT EXISTS " + table("users") + " ("
                        + "uuid CHAR(36) NOT NULL PRIMARY KEY,"
                        + "username VARCHAR(16) NULL,"
                        + "primary_group VARCHAR(64) NULL,"
                        + "prefix VARCHAR(255) NULL,"
                        + "suffix VARCHAR(255) NULL)",
                "CREATE TABLE IF NOT EXISTS " + table("user_groups") + " ("
                        + "uuid CHAR(36) NOT NULL,"
                        + "group_name VARCHAR(64) NOT NULL,"
                        + "PRIMARY KEY (uuid, group_name))",
                "CREATE TABLE IF NOT EXISTS " + table("user_permissions") + " ("
                        + "holder CHAR(36) NOT NULL,"
                        + "permission VARCHAR(255) NOT NULL,"
                        + "value TINYINT(1) NOT NULL DEFAULT 1,"
                        + "world VARCHAR(64) NOT NULL DEFAULT '',"
                        + "expiry BIGINT NOT NULL DEFAULT 0,"
                        + "PRIMARY KEY (holder, permission, world))",
        };
        try (Connection c = this.pool.getConnection(); Statement s = c.createStatement()) {
            for (String sql : ddl) {
                s.executeUpdate(sql);
            }
        }
    }

    @NotNull
    @Override
    public List<Group> loadGroups() throws SQLException {
        Map<String, Group> groups = new LinkedHashMap<>();
        try (Connection c = this.pool.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + table("groups"));
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Group g = new Group(rs.getString("name"));
                    g.displayName(rs.getString("display_name"));
                    g.prefix(rs.getString("prefix"));
                    g.suffix(rs.getString("suffix"));
                    g.weight(rs.getInt("weight"));
                    g.setDefault(rs.getBoolean("is_default"));
                    groups.put(g.name(), g);
                }
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT child, parent FROM " + table("group_parents"));
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Group g = groups.get(rs.getString("child"));
                    if (g != null) {
                        g.addParent(rs.getString("parent"));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT holder, permission, value, world, expiry FROM " + table("group_permissions"));
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Group g = groups.get(rs.getString("holder"));
                    if (g != null) {
                        g.nodes().add(readNode(rs));
                    }
                }
            }
        }
        return new ArrayList<>(groups.values());
    }

    @NotNull
    @Override
    public User loadUser(@NotNull UUID uuid) throws SQLException {
        User user = new User(uuid);
        String id = uuid.toString();
        try (Connection c = this.pool.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + table("users") + " WHERE uuid = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        user.username(rs.getString("username"));
                        user.primaryGroup(rs.getString("primary_group"));
                        user.prefix(rs.getString("prefix"));
                        user.suffix(rs.getString("suffix"));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT group_name FROM " + table("user_groups") + " WHERE uuid = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        user.addParent(rs.getString("group_name"));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT holder, permission, value, world, expiry FROM " + table("user_permissions") + " WHERE holder = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        user.nodes().add(readNode(rs));
                    }
                }
            }
        }
        return user;
    }

    @Override
    public void saveGroup(@NotNull Group group) throws SQLException {
        try (Connection c = this.pool.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO " + table("groups")
                                + " (name, display_name, prefix, suffix, weight, is_default) VALUES (?,?,?,?,?,?)"
                                + " ON DUPLICATE KEY UPDATE display_name=VALUES(display_name), prefix=VALUES(prefix),"
                                + " suffix=VALUES(suffix), weight=VALUES(weight), is_default=VALUES(is_default)")) {
                    ps.setString(1, group.name());
                    ps.setString(2, group.displayName());
                    ps.setString(3, group.prefix());
                    ps.setString(4, group.suffix());
                    ps.setInt(5, group.weight());
                    ps.setBoolean(6, group.isDefault());
                    ps.executeUpdate();
                }
                replaceParents(c, table("group_parents"), "child", group.name(), group.parents());
                replacePermissions(c, table("group_permissions"), group.name(), group.nodes());
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    @Override
    public void deleteGroup(@NotNull String name) throws SQLException {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        try (Connection c = this.pool.getConnection()) {
            c.setAutoCommit(false);
            try {
                execUpdate(c, "DELETE FROM " + table("groups") + " WHERE name = ?", lower);
                execUpdate(c, "DELETE FROM " + table("group_parents") + " WHERE child = ?", lower);
                execUpdate(c, "DELETE FROM " + table("group_parents") + " WHERE parent = ?", lower);
                execUpdate(c, "DELETE FROM " + table("group_permissions") + " WHERE holder = ?", lower);
                execUpdate(c, "DELETE FROM " + table("user_groups") + " WHERE group_name = ?", lower);
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    @Override
    public void saveUser(@NotNull User user) throws SQLException {
        String id = user.uuid().toString();
        try (Connection c = this.pool.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO " + table("users")
                                + " (uuid, username, primary_group, prefix, suffix) VALUES (?,?,?,?,?)"
                                + " ON DUPLICATE KEY UPDATE username=VALUES(username), primary_group=VALUES(primary_group),"
                                + " prefix=VALUES(prefix), suffix=VALUES(suffix)")) {
                    ps.setString(1, id);
                    ps.setString(2, user.username());
                    ps.setString(3, user.primaryGroup());
                    ps.setString(4, user.prefix());
                    ps.setString(5, user.suffix());
                    ps.executeUpdate();
                }
                replaceParents(c, table("user_groups"), "uuid", id, user.parents());
                replacePermissions(c, table("user_permissions"), id, user.nodes());
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    @Override
    public void close() {
        if (this.pool != null) {
            this.pool.close();
        }
    }

    // ---- helpers ----------------------------------------------------------------

    private void replaceParents(Connection c, String parentTable, String keyColumn,
                                String key, java.util.Collection<String> parents) throws SQLException {
        String parentColumn = keyColumn.equals("uuid") ? "group_name" : "parent";
        execUpdate(c, "DELETE FROM " + parentTable + " WHERE " + keyColumn + " = ?", key);
        if (parents.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO " + parentTable + " (" + keyColumn + ", " + parentColumn + ") VALUES (?, ?)")) {
            for (String parent : parents) {
                ps.setString(1, key);
                ps.setString(2, parent);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void replacePermissions(Connection c, String permTable, String holder,
                                    List<Node> nodes) throws SQLException {
        execUpdate(c, "DELETE FROM " + permTable + " WHERE holder = ?", holder);
        if (nodes.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO " + permTable + " (holder, permission, value, world, expiry) VALUES (?,?,?,?,?)")) {
            for (Node node : nodes) {
                ps.setString(1, holder);
                ps.setString(2, node.permission());
                ps.setBoolean(3, node.value());
                ps.setString(4, node.world() == null ? "" : node.world());
                ps.setLong(5, node.expiry());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void execUpdate(Connection c, String sql, String arg) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, arg);
            ps.executeUpdate();
        }
    }

    private static Node readNode(ResultSet rs) throws SQLException {
        return new Node(
                rs.getString("permission"),
                rs.getBoolean("value"),
                rs.getString("world"),   // '' -> null via Node's canonical constructor
                rs.getLong("expiry"));
    }

    private String table(String name) {
        return this.p + name;
    }
}
