package gg.euryalus.pex.storage;

import gg.euryalus.config.ConfigFile;
import gg.euryalus.storage.ConnectionPool;
import org.jetbrains.annotations.NotNull;

/**
 * Connection settings for the MySQL/MariaDB backend, read from the {@code storage} section
 * of {@code config.yml} and adapted into the core {@link ConnectionPool.Settings}.
 */
public record StorageCredentials(
        @NotNull String host,
        int port,
        @NotNull String database,
        @NotNull String username,
        @NotNull String password,
        @NotNull String properties,
        @NotNull String tablePrefix,
        int maximumPoolSize,
        long connectionTimeoutMs,
        long maxLifetimeMs) {

    /** The driver bundled by the core; resolved reflectively by the pool. */
    public static final String DRIVER_CLASS = "com.mysql.cj.jdbc.Driver";

    /** Reads the credentials out of the {@code storage} config section. */
    @NotNull
    public static StorageCredentials from(@NotNull ConfigFile config) {
        return new StorageCredentials(
                config.getString("storage.host", "localhost"),
                config.getInt("storage.port", 3306),
                config.getString("storage.database", "euryalus"),
                config.getString("storage.username", "euryalus"),
                config.getString("storage.password", ""),
                config.getString("storage.properties", "useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8"),
                config.getString("storage.table-prefix", "pex_"),
                config.getInt("storage.pool.maximum-pool-size", 10),
                config.getInt("storage.pool.connection-timeout-ms", 5000),
                config.getInt("storage.pool.max-lifetime-ms", 1_800_000));
    }

    /** @return the JDBC URL for this database (no credentials embedded) */
    @NotNull
    public String jdbcUrl() {
        String url = "jdbc:mysql://" + this.host + ":" + this.port + "/" + this.database;
        return this.properties.isBlank() ? url : url + "?" + this.properties;
    }

    /** @return the core pool settings derived from this config */
    @NotNull
    public ConnectionPool.Settings poolSettings() {
        return new ConnectionPool.Settings(jdbcUrl(), this.username, this.password, DRIVER_CLASS,
                this.maximumPoolSize, this.connectionTimeoutMs, this.maxLifetimeMs);
    }
}
