package gg.euryalus.pex.prefix;

import gg.euryalus.item.ItemBuilder;
import gg.euryalus.menu.Button;
import gg.euryalus.menu.Menu;
import gg.euryalus.scheduler.Schedulers;
import gg.euryalus.text.Text;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * The {@code /prefix} permission picker (step 2): a paginated, searchable list of the nodes the editor
 * may hand out, each showing a plain-language description and the target's current state. Clicking a
 * node toggles a personal grant through {@link PrefixSession#attemptToggleNode}, which re-validates the
 * full escalation guard against the live model — the menu itself grants nothing on its own authority.
 *
 * <p>The displayed set is {@link PrefixSession#grantableNodes(String)}, re-derived on every (re)build,
 * so it always reflects the editor's <em>current</em> reach; but display is not the guard — a fabricated
 * click on a node that was never rendered is still rejected at the write.</p>
 */
public final class PermissionPickerMenu extends Menu {

    private static final int PAGE_SIZE = 45;           // slots 0..44 are content; row 5 is navigation
    private static final int DESCRIPTION_WIDTH = 38;   // chars per wrapped lore line
    private static final int MAX_DESCRIPTION_LINES = 5;

    private static final int SLOT_PREV = 45;
    private static final int SLOT_SEARCH = 47;
    private static final int SLOT_BACK = 49;
    private static final int SLOT_CLEAR = 51;
    private static final int SLOT_NEXT = 53;

    private final PrefixSession session;
    private final Material filler;
    private final String filter;
    private int page;

    public PermissionPickerMenu(@NotNull PrefixSession session, @NotNull Material filler,
                                @Nullable String filter, int page) {
        super("<dark_gray>Permissions · <gray>" + session.targetName(), 6);
        this.session = session;
        this.filler = filler;
        this.filter = filter;
        this.page = Math.max(0, page);
    }

    @Override
    protected void build(@NotNull Player viewer) {
        List<String> nodes = this.session.grantableNodes(this.filter);
        int pages = Math.max(1, (nodes.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        if (this.page >= pages) {
            this.page = pages - 1;
        }

        if (nodes.isEmpty()) {
            setButton(22, Button.of(ItemBuilder.of(Material.BARRIER)
                    .name("<red>No grantable permissions")
                    .lore(hasFilter()
                            ? "<gray>Nothing matches <white>" + this.filter + "<gray>."
                            : "<gray>You have no (non-protected) nodes to hand out.")
                    .build()));
        } else {
            int start = this.page * PAGE_SIZE;
            for (int i = 0; i < PAGE_SIZE && start + i < nodes.size(); i++) {
                setButton(i, nodeButton(nodes.get(start + i)));
            }
        }

        buildNav(pages);
        fill(ItemBuilder.of(this.filler).name("<reset>").build());
    }

    private void buildNav(int pages) {
        if (this.page > 0) {
            setButton(SLOT_PREV, Button.of(ItemBuilder.of(Material.ARROW)
                            .name("<yellow>Previous page")
                            .lore("<gray>Page <white>" + this.page + "<gray>/<white>" + pages)
                            .build(),
                    click -> {
                        this.page--;
                        refresh();
                    }));
        }
        if (this.page < pages - 1) {
            setButton(SLOT_NEXT, Button.of(ItemBuilder.of(Material.ARROW)
                            .name("<yellow>Next page")
                            .lore("<gray>Page <white>" + (this.page + 2) + "<gray>/<white>" + pages)
                            .build(),
                    click -> {
                        this.page++;
                        refresh();
                    }));
        }

        setButton(SLOT_SEARCH, Button.of(ItemBuilder.of(Material.WRITABLE_BOOK)
                        .name("<gold>Search")
                        .lore(hasFilter()
                                        ? "<gray>Filter: <white>" + this.filter
                                        : "<gray>Filter the list by node name.",
                                "", "<yellow>Click, then type a term in chat")
                        .build(),
                this::openSearch));

        if (hasFilter()) {
            setButton(SLOT_CLEAR, Button.of(ItemBuilder.of(Material.BARRIER)
                            .name("<red>Clear search")
                            .lore("<gray>Show all grantable nodes again.")
                            .build(),
                    click -> new PermissionPickerMenu(this.session, this.filler, null, 0).open(click.player())));
        }

        setButton(SLOT_BACK, Button.of(ItemBuilder.of(Material.OAK_DOOR)
                        .name("<yellow>Back to editor")
                        .lore("<gray>Editing <white>" + this.session.targetName(),
                                "<dark_gray>Page <white>" + (this.page + 1) + "<dark_gray>/<white>" + pages)
                        .build(),
                click -> new PrefixEditorMenu(this.session, this.filler).open(click.player())));
    }

    private Button nodeButton(String node) {
        PrefixSession.NodeState state = this.session.nodeState(node);

        List<Component> lore = new ArrayList<>();
        String description = this.session.catalog().describe(node);
        if (description != null) {
            for (String line : wrap(description, DESCRIPTION_WIDTH, MAX_DESCRIPTION_LINES)) {
                lore.add(grayLine(line));
            }
        } else {
            lore.add(grayLine("No description provided."));
        }
        lore.add(Component.empty());
        lore.add(Text.item(stateLine(state)));
        lore.add(Component.empty());
        lore.add(Text.item(actionLine(state)));

        return Button.of(ItemBuilder.of(iconFor(state))
                        .name(Component.text(node, NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false))
                        .lore(lore)
                        .build(),
                click -> toggle(click.player(), node));
    }

    private void toggle(Player player, String node) {
        PrefixSession.Outcome outcome = this.session.attemptToggleNode(node, () -> { });
        if (outcome.ok()) {
            player.sendMessage(Text.mini("<green>" + outcome.message()));
            refresh(); // the online target's cached user is already updated; re-render reflects it
        } else {
            player.sendMessage(Text.mini("<red>" + outcome.message()));
            // Leave the menu as-is; the guard blocked the write, nothing changed.
        }
    }

    private void openSearch(@NotNull gg.euryalus.menu.Click click) {
        Player player = click.player();
        player.closeInventory();
        new TextInputPrompt(player,
                "<gold>Type a term to filter permissions, or <red>cancel<gold>.",
                term -> Schedulers.entity(player).run(() ->
                        new PermissionPickerMenu(this.session, this.filler, term, 0).open(player)),
                () -> Schedulers.entity(player).run(() ->
                        new PermissionPickerMenu(this.session, this.filler, this.filter, this.page).open(player)))
                .start();
    }

    private boolean hasFilter() {
        return this.filter != null && !this.filter.isBlank();
    }

    private static Material iconFor(PrefixSession.NodeState state) {
        return switch (state) {
            case GRANTED_DIRECT -> Material.LIME_DYE;
            case DENIED_DIRECT -> Material.RED_DYE;
            case INHERITED_TRUE -> Material.LIGHT_BLUE_DYE;
            case INHERITED_FALSE -> Material.ORANGE_DYE;
            case UNSET -> Material.GRAY_DYE;
        };
    }

    private static String stateLine(PrefixSession.NodeState state) {
        return switch (state) {
            case GRANTED_DIRECT -> "<green>● Personal grant";
            case DENIED_DIRECT -> "<red>● Personal deny";
            case INHERITED_TRUE -> "<aqua>● Granted via rank";
            case INHERITED_FALSE -> "<gold>● Denied via rank";
            case UNSET -> "<gray>○ Not set";
        };
    }

    private static String actionLine(PrefixSession.NodeState state) {
        return switch (state) {
            case GRANTED_DIRECT -> "<yellow>Click to revoke";
            case INHERITED_TRUE -> "<yellow>Click to pin a personal grant";
            default -> "<yellow>Click to grant";
        };
    }

    private static Component grayLine(String text) {
        return Component.text(text, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false);
    }

    /** Greedy word-wrap to {@code width} columns, capped at {@code maxLines} (last line gets an ellipsis). */
    private static List<String> wrap(String text, int width, int maxLines) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.trim().split("\\s+")) {
            if (line.length() > 0 && line.length() + 1 + word.length() > width) {
                lines.add(line.toString());
                line.setLength(0);
                if (lines.size() == maxLines - 1) {
                    // Squeeze the remainder onto the final line and stop.
                    line.append(word);
                    break;
                }
            }
            if (line.length() > 0) {
                line.append(' ');
            }
            line.append(word);
        }
        if (line.length() > 0) {
            lines.add(line.length() > width ? line.substring(0, width - 1) + "…" : line.toString());
        }
        return lines;
    }
}
