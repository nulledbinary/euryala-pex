package gg.euryalus.pex.model;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * A record of a <em>temporary rank grant</em> currently in force on a {@link User} (F3).
 *
 * <p>A temp grant follows a "replace + restore previous" model: when a rank is granted, the user's
 * permanent {@link User#parents() group membership} is REPLACED by the single granted rank, and the
 * baseline that was suspended is recorded here in {@link #restore()} so it can be reinstated exactly
 * when the grant {@linkplain #isExpired(long) expires} (or is revoked). This means a temporary rank
 * is privilege that must end on time and must survive a crash/restart — so the whole record is
 * persisted alongside the user, and an expired grant is unwound both by a live sweep and on the next
 * user load (whichever comes first).</p>
 *
 * <p>The record is immutable; the {@link User} swaps the whole reference when the grant changes,
 * so a half-mutated grant can never be observed.</p>
 *
 * @param rank      the granted group name (lower-cased), now the user's sole permanent parent
 * @param expiry    epoch milliseconds at which the grant lapses, or {@code 0} for a permanent grant
 *                  (which still REPLACES and records {@link #restore()}, so it remains revocable)
 * @param restore   the suspended baseline group names (lower-cased) to reinstate on expiry/revoke;
 *                  may be empty, meaning "back to no explicit groups" (i.e. the default group only)
 * @param grantedBy the UUID of whoever issued the grant (console grants record {@code null}),
 *                  retained for audit
 */
public record TempGrant(@NotNull String rank, long expiry,
                        @NotNull List<String> restore, @Nullable UUID grantedBy) {

    public TempGrant {
        Objects.requireNonNull(rank, "rank");
        rank = rank.toLowerCase(Locale.ROOT);
        Objects.requireNonNull(restore, "restore");
        // Defensive copy + canonicalise so the stored baseline can never be mutated from outside
        // (the restore target is privilege-bearing: corrupting it could strand a player with the
        // temp rank or strip a legitimate permanent rank).
        restore = restore.stream()
                .filter(Objects::nonNull)
                .map(g -> g.toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
    }

    /** @return {@code true} if this grant has a finite expiry (i.e. is not a permanent grant). */
    public boolean isTemporary() {
        return this.expiry > 0L;
    }

    /**
     * @param now the current instant (epoch ms)
     * @return {@code true} if this grant has lapsed and its baseline should be restored
     */
    public boolean isExpired(long now) {
        return this.expiry > 0L && this.expiry <= now;
    }
}
