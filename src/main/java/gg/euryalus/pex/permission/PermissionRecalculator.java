package gg.euryalus.pex.permission;

import java.util.UUID;

/**
 * Callback the {@link PermissionManager} fires after the model changes, so the Bukkit layer can
 * rebuild affected players' permission attachments. Decouples the (Bukkit-free) manager from the
 * attachment implementation.
 */
public interface PermissionRecalculator {

    /** Rebuilds and re-applies one online player's permissions. No-op if they're offline. */
    void recalculate(UUID uuid);

    /** Rebuilds every online player (used after a group edit, which can affect many). */
    void recalculateAll();

    /** A recalculator that does nothing, used before the Bukkit layer is wired up. */
    PermissionRecalculator NONE = new PermissionRecalculator() {
        @Override
        public void recalculate(UUID uuid) {
        }

        @Override
        public void recalculateAll() {
        }
    };
}
