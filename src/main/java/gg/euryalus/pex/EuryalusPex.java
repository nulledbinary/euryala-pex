package gg.euryalus.pex;

import gg.euryalus.config.ConfigFile;
import gg.euryalus.pex.api.PermissionService;
import gg.euryalus.pex.api.PexPermissionService;
import gg.euryalus.pex.command.GrantCommand;
import gg.euryalus.pex.command.PexCommands;
import gg.euryalus.pex.command.PrefixCommand;
import gg.euryalus.pex.display.ChatFormatter;
import gg.euryalus.pex.display.DisplayNames;
import gg.euryalus.pex.display.TabListUpdater;
import gg.euryalus.pex.permission.AttachmentService;
import gg.euryalus.pex.permission.GrantExpiryService;
import gg.euryalus.pex.permission.PermissionManager;
import gg.euryalus.pex.seed.DefaultRankLadder;
import gg.euryalus.pex.storage.MemoryStorage;
import gg.euryalus.pex.storage.PexStorage;
import gg.euryalus.pex.storage.SqlStorage;
import gg.euryalus.pex.storage.StorageCredentials;
import gg.euryalus.pex.storage.YamlStorage;
import gg.euryalus.plugin.EuryalusPlugin;
import org.jetbrains.annotations.NotNull;

import java.util.Locale;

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
        // F2 — seed the default staff rank ladder. Runs after loadGroups()/ensureDefaultGroup();
        // non-destructive and idempotent, so it is safe on every enable.
        DefaultRankLadder.seed(this.manager, getSLF4JLogger());

        AttachmentService attachments = new AttachmentService(this.manager,
                this.config.getBoolean("options.apply-attachments", true),
                this.config.getBoolean("options.expand-wildcards", true),
                this.config.getInt("options.recalculate-delay-ticks", 1));
        this.manager.recalculator(attachments);
        modules().register(attachments);

        // F3 — the live half of the temp-grant expiry guarantee. As a module it sweeps online players
        // and unwinds any grant whose expiry has passed, so an expired rank loses its privilege
        // promptly WITHOUT a relog (the on-load half in PermissionManager covers grants that lapse
        // while the server is down). Without this, privilege would outlive its authorization until the
        // next user load — a hole we treat with the same severity as a dupe.
        modules().register(new GrantExpiryService(this.manager,
                this.config.getInt("options.grant-sweep-interval-ticks", 20)));

        services().register(PermissionService.class, new PexPermissionService(this.manager));
        PexCommands.register(this);
        GrantCommand.register(this); // F3 — the /grant rank-grant GUI entry point
        PrefixCommand.register(this, this.config); // F4 — the /prefix identity editor (prefix/suffix + permission picker)

        // F5/F6 — chat and tab-list formatting, both driven by the F2 rank data (prefix/suffix).
        // One shared DisplayNames builds the component so chat and tab never drift.
        boolean formatChat = this.config.getBoolean("options.format-chat", true);
        boolean formatTab = this.config.getBoolean("options.format-tab", true);
        if (formatChat || formatTab) {
            DisplayNames displayNames = new DisplayNames(this.manager);
            if (formatChat) {
                new ChatFormatter(displayNames).register(this);
            }
            if (formatTab) {
                // The tab updater rides AttachmentService's post-apply seam (fires on join and on
                // every rank change, on the player's region thread — no polling).
                new TabListUpdater(displayNames).register(attachments);
            }
        }

        getSLF4JLogger().info("EuryalusPex enabled — storage: {}.", this.storageDescription);
    }

    @Override
    protected void disable() {
        if (this.manager != null) {
            this.manager.shutdown(); // synchronous flush + close
        }
    }

    /**
     * Opens the backend named by {@code storage.type} (default {@code yaml} — file-first, like
     * PermissionsEx; SQL is opt-in). Either backend falls back to an in-memory store, with a loud,
     * actionable log line, if it can't be initialised, so the server still boots. Also records
     * {@link #storageDescription()}.
     */
    private PexStorage openStorage() {
        String type = this.config.getString("storage.type", "yaml").toLowerCase(Locale.ROOT);
        return switch (type) {
            case "mysql", "mariadb", "sql" -> openSql();
            default -> openYaml();
        };
    }

    private PexStorage openYaml() {
        YamlStorage yaml = new YamlStorage(getDataFolder());
        try {
            yaml.init();
            this.storageDescription = "YAML files (" + getDataFolder().getName() + "/groups, /users)";
            getSLF4JLogger().info("Using {}.", this.storageDescription);
            return yaml;
        } catch (Exception e) {
            yaml.close();
            this.storageDescription = "in-memory fallback (file storage unavailable)";
            getSLF4JLogger().error("Could not initialise file storage under {} — EuryalusPex is "
                            + "running in-memory only, so changes will NOT persist. Cause: {}",
                    getDataFolder(), e.getMessage());
            return new MemoryStorage();
        }
    }

    private PexStorage openSql() {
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
