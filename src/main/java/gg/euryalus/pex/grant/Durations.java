package gg.euryalus.pex.grant;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parsing and formatting of temp-grant durations (F3). A duration is either {@code <number><unit>}
 * with unit {@code m}/{@code h}/{@code d}/{@code w} (minutes, hours, days, weeks), or the literal
 * {@code perm}/{@code permanent} for a non-expiring (but still revocable) grant.
 *
 * <p>Bounds are enforced because an unbounded or absurd duration is itself a small integrity risk —
 * a grant whose expiry overflows {@code long} or lands a million years out is, in effect, permanent
 * without being recorded as such. The maximum finite duration is one year; anything above is
 * rejected (use {@code perm} explicitly).</p>
 */
public final class Durations {

    private Durations() {
    }

    /** The sentinel {@link #millis()} value for a permanent (non-expiring) grant. */
    public static final long PERMANENT = 0L;

    /** Hard ceiling for a finite grant: one year. Beyond this, callers must use {@code perm}. */
    private static final long MAX_FINITE_MILLIS = TimeUnit.DAYS.toMillis(365L);

    private static final Pattern PATTERN = Pattern.compile("^(\\d+)\\s*([mhdw])$");

    /**
     * The outcome of parsing user-supplied duration text: either a valid result (with the resolved
     * milliseconds and whether it is permanent) or an error with a human-readable reason.
     */
    public record Result(boolean ok, long millis, boolean permanent, @Nullable String error) {

        static Result valid(long millis, boolean permanent) {
            return new Result(true, millis, permanent, null);
        }

        static Result invalid(@NotNull String error) {
            return new Result(false, 0L, false, error);
        }
    }

    /**
     * Parses a duration string. Whitespace is trimmed; case is ignored.
     *
     * @param raw the user input (e.g. {@code "30d"}, {@code "12h"}, {@code "perm"})
     * @return the parse result; {@link Result#ok()} is {@code false} with an {@link Result#error()}
     *         message on any malformed, non-positive, or out-of-bounds input
     */
    @NotNull
    public static Result parse(@Nullable String raw) {
        if (raw == null) {
            return Result.invalid("No duration given.");
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) {
            return Result.invalid("No duration given.");
        }
        if (s.equals("perm") || s.equals("permanent")) {
            return Result.valid(PERMANENT, true);
        }
        Matcher m = PATTERN.matcher(s);
        if (!m.matches()) {
            return Result.invalid("Use <number><unit> like 30d, 12h, 90m, 2w — or 'perm'.");
        }
        long amount;
        try {
            amount = Long.parseLong(m.group(1));
        } catch (NumberFormatException e) {
            return Result.invalid("That number is too large.");
        }
        if (amount <= 0) {
            return Result.invalid("Duration must be positive.");
        }
        long unitMillis = switch (m.group(2)) {
            case "m" -> TimeUnit.MINUTES.toMillis(1);
            case "h" -> TimeUnit.HOURS.toMillis(1);
            case "d" -> TimeUnit.DAYS.toMillis(1);
            case "w" -> TimeUnit.DAYS.toMillis(7);
            default -> 0L; // unreachable: the regex constrains the unit
        };
        // Overflow-safe multiply: a duration that overflows long would wrap to a near-instant or
        // negative expiry, which could either fire immediately or never — both are wrong.
        long millis;
        try {
            millis = Math.multiplyExact(amount, unitMillis);
        } catch (ArithmeticException e) {
            return Result.invalid("That duration is too long — use 'perm' for a permanent grant.");
        }
        if (millis > MAX_FINITE_MILLIS) {
            return Result.invalid("Max finite duration is 365 days — use 'perm' for longer.");
        }
        return Result.valid(millis, false);
    }

    /**
     * Resolves a parsed duration to an absolute expiry instant.
     *
     * @param now    the current instant (epoch ms)
     * @param millis the duration in ms, or {@link #PERMANENT} for a non-expiring grant
     * @return the epoch-ms expiry, or {@code 0} for permanent
     */
    public static long expiryAt(long now, long millis) {
        if (millis <= 0L) {
            return 0L;
        }
        return Math.addExact(now, millis);
    }

    /**
     * @param millis a duration in milliseconds, or {@link #PERMANENT}
     * @return a compact human label (e.g. {@code "Permanent"}, {@code "30d"}, {@code "1h 30m"})
     */
    @NotNull
    public static String describe(long millis) {
        if (millis <= 0L) {
            return "Permanent";
        }
        long totalMinutes = millis / 60_000L;
        long weeks = totalMinutes / (7 * 24 * 60);
        totalMinutes %= (7 * 24 * 60);
        long days = totalMinutes / (24 * 60);
        totalMinutes %= (24 * 60);
        long hours = totalMinutes / 60;
        long minutes = totalMinutes % 60;

        StringBuilder sb = new StringBuilder();
        if (weeks > 0) {
            sb.append(weeks).append("w ");
        }
        if (days > 0) {
            sb.append(days).append("d ");
        }
        if (hours > 0) {
            sb.append(hours).append("h ");
        }
        if (minutes > 0 || sb.length() == 0) {
            sb.append(minutes).append("m ");
        }
        return sb.toString().trim();
    }

    /**
     * @param expiry an absolute expiry (epoch ms), or {@code 0} for permanent
     * @param now    the current instant (epoch ms)
     * @return a label for the remaining time, e.g. {@code "Permanent"} or {@code "expires in 29m"}
     */
    @NotNull
    public static String describeRemaining(long expiry, long now) {
        if (expiry <= 0L) {
            return "Permanent";
        }
        long remaining = expiry - now;
        if (remaining <= 0L) {
            return "expired";
        }
        return "expires in " + describe(remaining);
    }
}
