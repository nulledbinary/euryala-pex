package gg.euryalus.pex.grant;

import gg.euryalus.event.EventSubscription;
import gg.euryalus.event.Events;
import gg.euryalus.pex.model.Group;
import gg.euryalus.scheduler.Schedulers;
import gg.euryalus.scheduler.Task;
import gg.euryalus.text.Text;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Step 2b of {@code /grant}: the bespoke custom-duration input. The core's chest-menu framework has
 * no anvil-text support, and an anvil view opened from a Folia region thread is fragile, so this uses
 * a clean, robust <b>one-shot chat prompt</b> instead: the player is asked to type a duration, the
 * next message from THAT player is intercepted (and suppressed from public chat), parsed, and — on a
 * valid duration — applied through the same {@link GrantSession#attemptGrant} guard as the preset
 * buttons. Typing {@code cancel} aborts. The prompt self-expires after a timeout so a never-answered
 * prompt can't leak a dangling listener.
 *
 * <p>Input method used: <b>chat prompt</b> (not anvil) — see the class doc above for why.</p>
 */
public final class CustomDurationPrompt {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    /** How long the player has to answer before the prompt quietly expires (in ticks: 60s). */
    private static final long TIMEOUT_TICKS = 20L * 60L;

    private final GrantSession session;
    private final Group rank;

    public CustomDurationPrompt(@NotNull GrantSession session, @NotNull Group rank) {
        this.session = session;
        this.rank = rank;
    }

    /**
     * Begins the prompt for {@code player}. Registers a one-shot chat interceptor scoped to this
     * player and arms a timeout. Idempotent guards ({@link AtomicBoolean}) ensure the grant is
     * applied at most once even if chat and timeout race.
     *
     * @param player the granter typing the duration (also the GUI driver)
     */
    public void start(@NotNull Player player) {
        UUID granterId = player.getUniqueId();
        player.sendMessage(Text.mini(
                "<gold>Type a duration for <white>" + Text.plain(GrantSession.rankDisplay(this.rank))
                        + "<gold> in chat — e.g. <white>60d<gold>, <white>12h<gold>, <white>90m<gold>, "
                        + "or <white>perm<gold>. Type <red>cancel<gold> to abort."));

        AtomicBoolean done = new AtomicBoolean(false);

        // Intercept only THIS player's next chat message; cancel it so the duration text never hits
        // public chat. biHandler gives us the subscription so we can unregister immediately.
        EventSubscription<AsyncChatEvent> subscription = Events
                .subscribe(this.session.manager() == null ? null : pluginUnused(), AsyncChatEvent.class,
                        EventPriority.LOWEST)
                .filter(e -> e.getPlayer().getUniqueId().equals(granterId))
                .biHandler((sub, event) -> {
                    event.setCancelled(true); // suppress from public chat regardless of outcome
                    if (!done.compareAndSet(false, true)) {
                        return; // already handled (timeout fired first)
                    }
                    sub.close();
                    String input = PLAIN.serialize(event.message()).trim();
                    // Chat fires async / off the region thread: hop back before touching the model.
                    Schedulers.sync().run(() -> handleInput(player, input));
                });

        // Timeout: if no message arrives, tear the listener down so it never leaks.
        Task timeout = Schedulers.sync().after(TIMEOUT_TICKS).run(() -> {
            if (done.compareAndSet(false, true)) {
                subscription.close();
                if (player.isOnline()) {
                    player.sendMessage(Text.mini("<gray>Custom duration prompt timed out."));
                }
            }
        });
        // If chat wins, cancel the pending timeout via the done-guard above; the timeout task simply
        // no-ops when it finds done already set. (No explicit cancel needed for correctness.)
        bindTimeoutToSubscription(timeout);
    }

    private void handleInput(Player player, String input) {
        if (input.equalsIgnoreCase("cancel")) {
            player.sendMessage(Text.mini("<gray>Grant cancelled."));
            return;
        }
        Durations.Result parsed = Durations.parse(input);
        if (!parsed.ok()) {
            player.sendMessage(Text.mini("<red>" + parsed.error() + " <gray>Grant cancelled — "
                    + "re-run <white>/grant " + this.session.targetName() + "<gray> to try again."));
            return;
        }
        GrantSession.Outcome outcome = this.session.attemptGrant(this.rank.name(), parsed.millis(),
                () -> player.sendMessage(Text.mini("<green>Grant applied.")));
        if (outcome.ok()) {
            player.sendMessage(Text.mini("<green>" + outcome.message()));
        } else {
            player.sendMessage(Text.mini("<red>" + outcome.message()));
        }
    }

    // ---- small helpers to keep the start() body readable -------------------------

    private static org.bukkit.plugin.Plugin pluginUnused() {
        return gg.euryalus.Euryalus.plugin();
    }

    private void bindTimeoutToSubscription(Task timeout) {
        // No-op holder: the timeout's lifecycle is governed by the shared done-guard. Kept as a seam
        // in case a future change wants to hard-cancel the timeout when chat wins.
    }
}
