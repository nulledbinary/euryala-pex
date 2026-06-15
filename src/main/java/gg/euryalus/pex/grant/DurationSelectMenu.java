package gg.euryalus.pex.grant;

import gg.euryalus.item.ItemBuilder;
import gg.euryalus.menu.Button;
import gg.euryalus.menu.Menu;
import gg.euryalus.pex.model.Group;
import gg.euryalus.text.Text;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.TimeUnit;

/**
 * Step 2 of {@code /grant}: pick how long the rank lasts. Preset buttons apply the grant and close;
 * a <b>Permanent</b> button applies a non-expiring (still revocable) grant; a <b>Custom</b> button
 * opens the bespoke chat-based duration input ({@link CustomDurationPrompt}, "step 2b").
 *
 * <p>Every apply — preset, permanent, or custom — funnels through
 * {@link GrantSession#attemptGrant}, which re-validates permission and the escalation guard against
 * the live model. The menu is purely presentational; it grants nothing on its own authority.</p>
 */
public final class DurationSelectMenu extends Menu {

    /** A labelled duration preset. {@code millis <= 0} denotes the permanent option. */
    private record Preset(String label, long millis, Material icon) {
    }

    private static final Preset[] PRESETS = {
            new Preset("30 days", TimeUnit.DAYS.toMillis(30), Material.CLOCK),
            new Preset("15 days", TimeUnit.DAYS.toMillis(15), Material.CLOCK),
            new Preset("7 days", TimeUnit.DAYS.toMillis(7), Material.CLOCK),
            new Preset("24 hours", TimeUnit.HOURS.toMillis(24), Material.CLOCK),
            new Preset("12 hours", TimeUnit.HOURS.toMillis(12), Material.CLOCK),
            new Preset("1 hour", TimeUnit.HOURS.toMillis(1), Material.CLOCK),
            new Preset("30 minutes", TimeUnit.MINUTES.toMillis(30), Material.CLOCK),
            new Preset("10 minutes", TimeUnit.MINUTES.toMillis(10), Material.CLOCK),
    };

    private static final int[] PRESET_SLOTS = {10, 11, 12, 13, 14, 15, 16, 19};

    private final GrantSession session;
    private final Group rank;
    private final Material filler;

    public DurationSelectMenu(@NotNull GrantSession session, @NotNull Group rank, @NotNull Material filler) {
        super("<dark_gray>Duration · <gray>" + rank.name(), 4);
        this.session = session;
        this.rank = rank;
        this.filler = filler;
    }

    @Override
    protected void build(@NotNull Player viewer) {
        for (int i = 0; i < PRESETS.length; i++) {
            Preset preset = PRESETS[i];
            setButton(PRESET_SLOTS[i], Button.of(ItemBuilder.of(preset.icon())
                            .name("<aqua>" + preset.label())
                            .lore("<gray>Grant <white>" + Text.plain(GrantSession.rankDisplay(this.rank))
                                            + "<gray> for <white>" + preset.label() + "<gray>.",
                                    "", "<yellow>Click to apply")
                            .build(),
                    click -> apply(click.player(), preset.millis())));
        }

        // Permanent (non-expiring, still revocable).
        setButton(22, Button.of(ItemBuilder.of(Material.BEACON)
                        .name("<light_purple>Permanent")
                        .lore("<gray>Grant with no expiry.",
                                "<dark_gray>(still revocable to the prior rank)",
                                "", "<yellow>Click to apply")
                        .glow()
                        .build(),
                click -> apply(click.player(), Durations.PERMANENT)));

        // Custom duration input (chat prompt — step 2b).
        setButton(24, Button.of(ItemBuilder.of(Material.WRITABLE_BOOK)
                        .name("<gold>Custom…")
                        .lore("<gray>Type a duration like <white>60d<gray>, <white>12h<gray>, <white>90m<gray>.",
                                "", "<yellow>Click, then type it in chat")
                        .build(),
                click -> {
                    Player player = click.player();
                    player.closeInventory();
                    new CustomDurationPrompt(this.session, this.rank).start(player);
                }));

        // Back to rank select.
        setButton(31, Button.of(ItemBuilder.of(Material.ARROW)
                        .name("<gray>Back")
                        .lore("<dark_gray>Return to rank selection")
                        .build(),
                click -> new RankSelectMenu(this.session, this.filler).open(click.player())));

        fill(ItemBuilder.of(this.filler).name("<reset>").build());
    }

    /** Runs an apply through the session guard and reports the outcome, closing on success. */
    private void apply(Player player, long millis) {
        GrantSession.Outcome outcome = this.session.attemptGrant(this.rank.name(), millis, () -> {
            player.sendMessage(Text.mini("<green>Grant applied."));
        });
        if (outcome.ok()) {
            player.sendMessage(Text.mini("<green>" + outcome.message()));
            player.closeInventory();
        } else {
            player.sendMessage(Text.mini("<red>" + outcome.message()));
            // Keep the menu open so they can pick a valid action; the guard already blocked the write.
        }
    }
}
