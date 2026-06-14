package gg.euryalus.pex;

import gg.euryalus.config.ConfigFile;
import gg.euryalus.pex.api.PermissionService;
import gg.euryalus.pex.api.PexPermissionService;
import gg.euryalus.pex.command.PexCommands;
import gg.euryalus.pex.permission.AttachmentService;
import gg.euryalus.pex.permission.PermissionManager;
import gg.euryalus.pex.storage.MemoryStorage;
import gg.euryalus.pex.storage.PexStorage;
import gg.euryalus.pex.storage.SqlStorage;
import gg.euryalus.pex.storage.StorageCredentials;
import gg.euryalus.plugin.EuryalusPlugin;
import org.jetbrains.annotations.NotNull;

/**
 * EuryalusPex — a Euryalus-native permissions engine: groups with multi-parent inheritance,
 * weighted meta (prefix/suffix), per-world and temporary nodes, wildcard/negation resolution, a
 * MySQL/MariaDB backend, and a {@link PermissionService} published on the Euryalus service
 * registry. Resolved permissions are pushed onto Bukkit, so a plain {@code hasPermission} — and
 * therefore every other plugin — reflects EuryalusPex.
 *
 * <p>It depends on nothing but the Euryalus core: the connection pool and the JDBC driver both
 * come from there. If the database can't be reached at boot it degrades to an in-memory store
 * and logs how to reconnect with {@code /pex reload}, rather than locking the server out.</p>
 */
public final class EuryalusPex extends EuryalusPlugin {

    private ConfigFile config;
    private PermissionManager manager;
    private String storageDescription = "unknown";

    @Override
    protected void enable() {
        this.config = config("config.yml");
        String defaultGroup = this.config.getString("default-group", "default");

        this.manager = new PermissionManager(this, openStorage(), defaultGroup);
        loadGroupsSafely();

        AttachmentService attachments = new AttachmentService(this.manager,
                this.config.getBoolean("options.apply-attachments", true),
                this.config.getBoolean("options.expand-wildcards", true),
                this.config.getInt("options.recalculate-delay-ticks", 1));
        this.manager.recalculator(attachments);
        modules().register(attachments);

        services().register(PermissionService.class, new PexPermissionService(this.manager));
        PexCommands.register(this);

        getSLF4JLogger().info("EuryalusPex enabled — storage: {}.", this.storageDescription);
    }

    @Override
    protected void disable() {
        if (this.manager != null) {
            this.manager.shutdown(); // synchronous flush + close
        }
    }

    /**
     * Opens the configured backend, falling back to an in-memory store (with a loud, actionable
     * log line) if the database can't be reached. Also records {@link #storageDescription()}.
     */
    private PexStorage openStorage() {
        StorageCredentials credentials = StorageCredentials.from(this.config);
        SqlStorage sql = new SqlStorage(credentials);
        try {
            sql.init();
            this.storageDescription = "MySQL " + credentials.host() + ":" + credentials.port()
                    + "/" + credentials.database();
            getSLF4JLogger().info("Connected to {}.", this.storageDescription);
            return sql;
        } catch (Exception e) {
            sql.close();
            this.storageDescription = "in-memory fallback (database unreachable)";
            getSLF4JLogger().error("Could not connect to the database at {}:{}/{} — EuryalusPex is "
                            + "running in-memory only, so changes will NOT persist. Fix the 'storage' "
                            + "section of config.yml and run /pex reload. Cause: {}",
                    credentials.host(), credentials.port(), credentials.database(), e.getMessage());
            return new MemoryStorage();
        }
    }

    private void loadGroupsSafely() {
        try {
            this.manager.loadGroups();
        } catch (Exception e) {
            getSLF4JLogger().error("Failed to load groups from storage", e);
        }
    }

    /**
     * Reloads {@code config.yml}, re-opens the storage backend (reconnecting if the database has
     * since become reachable), re-reads groups and recalculates online players. Invoked by
     * {@code /pex reload}. Note: attachment options read at enable apply on next boot.
     */
    public void reloadAll() {
        this.config.reload();
        this.manager.storage(openStorage());
        loadGroupsSafely();
        this.manager.recalculateAll();
    }

    /** @return the live permission manager */
    @NotNull
    public PermissionManager manager() {
        return this.manager;
    }

    /** @return a human-readable description of the active storage backend */
    @NotNull
    public String storageDescription() {
        return this.storageDescription;
    }
}
