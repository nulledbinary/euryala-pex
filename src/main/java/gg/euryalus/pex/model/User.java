package gg.euryalus.pex.model;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A player's permission holder, keyed by {@link UUID}.
 *
 * <p>A user's {@link #parents() parents} are the groups they belong to. Beyond that they may
 * carry their own ad-hoc {@link Node}s and an optional prefix/suffix override that wins over
 * any group meta.</p>
 */
public final class User extends PermissionHolder {

    private final UUID uuid;
    private String username;
    private String primaryGroup;
    private String prefix;
    private String suffix;
    private TempGrant tempGrant;

    public User(@NotNull UUID uuid) {
        this.uuid = uuid;
    }

    @NotNull
    @Override
    public String identifier() {
        return this.uuid.toString();
    }

    @NotNull
    public UUID uuid() {
        return this.uuid;
    }

    /** @return the last-seen username, or {@code null} if never recorded */
    @Nullable
    public String username() {
        return this.username;
    }

    public void username(@Nullable String username) {
        this.username = username;
    }

    /** @return the group this user is primarily shown as belonging to, or {@code null} for the default */
    @Nullable
    public String primaryGroup() {
        return this.primaryGroup;
    }

    public void primaryGroup(@Nullable String primaryGroup) {
        this.primaryGroup = primaryGroup;
    }

    /** @return a per-user prefix override that wins over group prefixes, or {@code null} */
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

    // ---- temporary rank grant (F3) ----------------------------------------------

    /** @return the active temporary rank grant, or {@code null} if the user has none */
    @Nullable
    public TempGrant tempGrant() {
        return this.tempGrant;
    }

    /**
     * Sets (or clears, with {@code null}) the raw temp-grant record. Prefer the lifecycle methods
     * {@link #applyTempGrant} / {@link #restoreTempGrant} / {@link #clearTempGrant}, which keep the
     * grant and the user's {@link #parents()} consistent; this setter exists only for the storage
     * layer to rehydrate the field on load.
     */
    public void tempGrant(@Nullable TempGrant tempGrant) {
        this.tempGrant = tempGrant;
    }

    /** @return {@code true} if a temp grant is currently in force on this user */
    public boolean hasTempGrant() {
        return this.tempGrant != null;
    }

    /**
     * Applies a temporary grant of {@code rank} expiring at {@code expiry} (epoch ms; {@code 0} =
     * permanent), recording the baseline to reinstate later. This is the single atomic in-memory
     * mutation behind a grant — the caller persists the whole user afterwards.
     *
     * <p><b>Baseline preservation.</b> If a temp grant is ALREADY active, the recorded baseline is
     * reused, so re-granting while a grant is live never lets the baseline become an intermediate
     * temp rank — the original permanent membership is always what gets restored. Otherwise the
     * baseline is the user's current {@link #parents() parents}.</p>
     *
     * <p>After this call, {@link #parents()} is exactly {@code [rank]} (replace semantics) and the
     * primary group points at {@code rank}.</p>
     *
     * @param rank      the group to grant (lower-cased internally)
     * @param expiry    epoch ms at which the grant lapses, or {@code 0} for a permanent (still
     *                  revocable) grant
     * @param grantedBy the granter's UUID, or {@code null} for console
     */
    public void applyTempGrant(@NotNull String rank, long expiry, @Nullable UUID grantedBy) {
        List<String> baseline = this.tempGrant != null
                ? this.tempGrant.restore()           // preserve the ORIGINAL permanent baseline
                : new ArrayList<>(this.parents());
        TempGrant grant = new TempGrant(rank, expiry, baseline, grantedBy);

        this.parents.clear();
        this.parents.add(grant.rank()); // canonicalised (lower-cased) by the record
        this.primaryGroup = grant.rank();
        this.tempGrant = grant;
    }

    /**
     * Reinstates the suspended baseline and clears the grant — the inverse of
     * {@link #applyTempGrant}. Safe to call when no grant is active (a no-op). Used by both the live
     * expiry sweep and the expiry-on-load path.
     *
     * @return {@code true} if a grant was present and has now been restored
     */
    public boolean restoreTempGrant() {
        TempGrant grant = this.tempGrant;
        if (grant == null) {
            return false;
        }
        this.parents.clear();
        this.parents.addAll(grant.restore());
        // Re-point the primary group at the (new) heaviest-ish baseline group, or null if none.
        this.primaryGroup = grant.restore().isEmpty() ? null : grant.restore().get(0);
        this.tempGrant = null;
        return true;
    }

    /**
     * Drops the temp-grant record <em>without</em> touching {@link #parents()}. Used when an admin
     * takes explicit manual control of the user's groups while a grant is active: the current
     * (possibly admin-edited) parents are kept as-is, and the now-meaningless restore target is
     * discarded so it can never later overwrite the admin's intent.
     *
     * @return {@code true} if a grant was present and has now been cleared
     */
    public boolean clearTempGrant() {
        if (this.tempGrant == null) {
            return false;
        }
        this.tempGrant = null;
        return true;
    }
}
