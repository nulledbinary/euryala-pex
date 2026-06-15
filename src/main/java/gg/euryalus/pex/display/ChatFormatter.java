package gg.euryalus.pex.display;

import gg.euryalus.event.Events;
import gg.euryalus.plugin.EuryalusPlugin;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.jetbrains.annotations.NotNull;

/**
 * F5 — Hypixel-style chat formatting. Renders every chat line as
 * {@code <rank-prefixed name>: <message>}, e.g. {@code ADMIN Bob: hello}, using the shared
 * {@link DisplayNames} so chat and the tab list (F6) stay identical.
 *
 * <p>This subscribes to Paper's modern {@link AsyncChatEvent} and installs a {@code renderer}
 * rather than rewriting {@code setMessage(...)} on the deprecated {@code AsyncPlayerChatEvent}; the
 * renderer composes the final {@link Component} from already-parsed pieces.</p>
 */
public final class ChatFormatter {

    private final DisplayNames displayNames;

    public ChatFormatter(@NotNull DisplayNames displayNames) {
        this.displayNames = displayNames;
    }

    /**
     * Subscribes the chat renderer, binding it to {@code plugin} so it is torn down on disable.
     * Only call this when {@code options.format-chat} is enabled.
     *
     * @param plugin the owning plugin (subscription lifecycle)
     */
    public void register(@NotNull EuryalusPlugin plugin) {
        Events.subscribe(plugin, AsyncChatEvent.class, org.bukkit.event.EventPriority.NORMAL)
                .handler(event -> event.renderer((source, sourceDisplayName, message, viewer) -> {
                    // CHAT-INJECTION GUARD — DO NOT CHANGE.
                    // `message` is the player's chat content, already an Adventure Component. It is
                    // appended AS-IS. We must NEVER serialize it to a string and re-parse it through
                    // Text.legacy / MiniMessage, and must never run any player input through a
                    // colour/markup parser. Doing so would let players inject colour codes,
                    // formatting, or click/hover events into chat. ONLY the admin-controlled
                    // prefix/suffix (inside DisplayNames) are parsed.
                    Component name = this.displayNames.displayName(source);
                    return name
                            .append(Component.text(": ", NamedTextColor.WHITE))
                            .append(message);
                }))
                .bindWith(plugin);
    }
}
