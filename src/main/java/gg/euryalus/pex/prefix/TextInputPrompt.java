package gg.euryalus.pex.prefix;

import gg.euryalus.event.EventSubscription;
import gg.euryalus.event.Events;
import gg.euryalus.scheduler.Schedulers;
import gg.euryalus.text.Text;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * A reusable one-shot chat-input prompt for the {@code /prefix} GUIs (set prefix, set suffix, search).
 *
 * <p>It is the same robust pattern {@link gg.euryalus.pex.grant.CustomDurationPrompt} uses, and for the
 * same reasons: the core's chest-menu framework has no text-entry widget, and an anvil view opened from
 * a Folia region thread is fragile — so we intercept the player's <b>next</b> chat message instead. That
 * message is suppressed from public chat, the listener unregisters immediately, and the trimmed text is
 * handed to the handler back on the main thread. Typing {@code cancel} aborts; an unanswered prompt
 * self-expires after a timeout so it can never leak a dangling listener. An {@link AtomicBoolean} makes
 * chat-vs-timeout races resolve to exactly one outcome.</p>
 */
public final class TextInputPrompt {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    /** How long the player has to answer before the prompt quietly expires (in ticks: 60s). */
    private static final long TIMEOUT_TICKS = 20L * 60L;

    private final Player player;
    private final String promptMiniMessage;
    private final Consumer<String> onInput;
    private final Runnable onCancel;

    /**
     * @param player            the player who will type the input (also the GUI driver)
     * @param promptMiniMessage the instruction line shown before input, as MiniMessage markup
     * @param onInput           receives the trimmed, non-cancel input on the main thread
     * @param onCancel          optional; run on the main thread if the player types {@code cancel} (may be {@code null})
     */
    public TextInputPrompt(@NotNull Player player, @NotNull String promptMiniMessage,
                           @NotNull Consumer<String> onInput, @Nullable Runnable onCancel) {
        this.player = player;
        this.promptMiniMessage = promptMiniMessage;
        this.onInput = onInput;
        this.onCancel = onCancel;
    }

    /** Begins the prompt: sends the instruction and arms the one-shot interceptor and its timeout. */
    public void start() {
        UUID playerId = this.player.getUniqueId();
        this.player.sendMessage(Text.mini(this.promptMiniMessage));

        AtomicBoolean done = new AtomicBoolean(false);

        EventSubscription<AsyncChatEvent> subscription = Events
                .subscribe(AsyncChatEvent.class, EventPriority.LOWEST)
                .filter(e -> e.getPlayer().getUniqueId().equals(playerId))
                .biHandler((sub, event) -> {
                    event.setCancelled(true); // never let the typed value reach public chat
                    if (!done.compareAndSet(false, true)) {
                        return; // timeout already fired
                    }
                    sub.close();
                    String input = PLAIN.serialize(event.message()).trim();
                    // Chat fires async / off the region thread: hop back before touching the model or GUI.
                    Schedulers.sync().run(() -> handle(input));
                });

        Schedulers.sync().after(TIMEOUT_TICKS).run(() -> {
            if (done.compareAndSet(false, true)) {
                subscription.close();
                if (this.player.isOnline()) {
                    this.player.sendMessage(Text.mini("<gray>Input prompt timed out."));
                }
            }
        });
    }

    private void handle(String input) {
        if (input.equalsIgnoreCase("cancel")) {
            this.player.sendMessage(Text.mini("<gray>Cancelled."));
            if (this.onCancel != null) {
                this.onCancel.run();
            }
            return;
        }
        this.onInput.accept(input);
    }
}
