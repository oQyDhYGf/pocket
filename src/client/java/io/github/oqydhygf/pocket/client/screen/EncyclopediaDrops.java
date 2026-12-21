package io.github.oqydhygf.pocket.client.screen;

import static io.github.oqydhygf.pocket.client.screen.PocketStyle.AMBER;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.MUTED;
import static io.github.oqydhygf.pocket.client.screen.PocketStyle.TEXT;

import io.github.oqydhygf.pocket.client.PocketClient;
import io.github.oqydhygf.pocket.client.encyclopedia.MetricValue;
import io.github.oqydhygf.pocket.sync.SyncPayloads;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.JukeboxSong;
import org.jspecify.annotations.Nullable;

/** The entity encyclopedia's drops: each item's odds without Looting and with Looting III. */
final class EncyclopediaDrops {
    /** Roman numerals for the levels in {@link SyncPayloads#LOOTING}. */
    private static final String[] LEVELS = {"0", "III"};

    private static final int ICON = 22;

    private static final String NOTE =
            UiText.mark(
                    "Chance of at least one, and how many can drop, for a player kill without Looting and with Looting III. Drops marked * need a condition (hover to see it); their odds assume it holds. Hover an item for its average. Not listed: equipment a mob carries, and drops from its own code like the wither's nether star.");

    /** Marks drops that need a condition. */
    private static final String CONDITIONAL = "*";

    private static final String ESTIMATED =
            UiText.mark(
                    "Estimated from simulated kills: this loot table uses rules the exact calculation cannot read.");

    private EncyclopediaDrops() {}

    /** The state to show; the screen rebuilds the rows whenever it changes. */
    record State(
            boolean inWorld,
            boolean server,
            boolean available,
            SyncPayloads.@Nullable LootReport report) {
        static State of(Minecraft minecraft, net.minecraft.world.entity.EntityType<?> type) {
            var data = PocketClient.serverData();
            boolean inWorld = minecraft.level != null && minecraft.getConnection() != null;
            boolean server = inWorld && data != null && data.lootServer();
            boolean available = server && data.lootAvailable();
            return new State(inWorld, server, available, available ? data.loot(type) : null);
        }
    }

    private static final int LINE = 20;

    static final int HEADER_HEIGHT = 13;
    static final String HEADER_KEY = "drops-header";

    /** Shared column sizing for the scrolling and sticky Drops column headers. */
    record Header(Widths widths, boolean estimated) {
        void draw(
                GuiGraphicsExtractor graphics,
                Font font,
                int screenWidth,
                int x,
                int y,
                int width,
                boolean hovered,
                int mouseX,
                int mouseY) {
            if (hovered)
                graphics.setTooltipForNextFrame(
                        font,
                        font.split(
                                Component.literal(note(estimated)),
                                Math.min(300, screenWidth - 24)),
                        mouseX,
                        mouseY);
            var columns = widths.at(x, width);
            for (int i = 0; i < LEVELS.length; i++) {
                String label = levelLabel(i);
                graphics.text(font, label, columns.rights()[i] - font.width(label), y, MUTED);
            }
        }
    }

    static Header addRows(
            List<PocketList.Row> rows, Font font, PocketList list, int screenWidth, State state) {
        String message =
                !state.inWorld()
                        ? UiText.mark("Join a world to see drops.")
                        : !state.server()
                                ? UiText.mark("Drop chances need Pocket on the server.")
                                : !state.available()
                                        ? UiText.mark(
                                                "This server does not share drop chances with you.")
                                        : state.report() == null
                                                ? UiText.mark("Working out drops…")
                                                : !state.report().hasTable()
                                                        ? UiText.mark("No loot table.")
                                                        : state.report().drops().isEmpty()
                                                                ? UiText.mark(
                                                                        "Its loot table drops nothing. Some mobs drop items from their own code instead, such as the wither's nether star, or drop only what they carry.")
                                                                : null;
        if (message != null) {
            rows.add(EncyclopediaRows.text(font, list, message, MUTED));
            return null;
        }
        var report = state.report();
        // Counts sit in a slot as wide as the widest, so every chance lines up above the next.
        int countSlot = 0, chanceSlot = 0, label = 0;
        for (var drop : report.drops())
            for (var odds : drop.odds()) {
                chanceSlot =
                        Math.max(
                                chanceSlot, font.width(percent(odds.chance(), report.estimated())));
                if (odds.chance() > 0) countSlot = Math.max(countSlot, font.width(count(odds)));
            }
        for (int i = 0; i < LEVELS.length; i++) label = Math.max(label, font.width(levelLabel(i)));
        // Columns as wide as their contents; the item names get the rest.
        var columns =
                new Widths(
                        countSlot,
                        Math.max(label, chanceSlot + 6 + countSlot) + 14,
                        Math.max(label, chanceSlot) + 14);
        Header header = new Header(columns, report.estimated());
        rows.add(headerRow(font, screenWidth, header));
        for (var drop : report.drops())
            rows.add(dropRow(font, screenWidth, drop, report.estimated(), columns));
        return header;
    }

    private static String note(boolean estimated) {
        return estimated ? UiText.text(NOTE) + "\n" + UiText.text(ESTIMATED) : UiText.text(NOTE);
    }

    /**
     * The count slot and column widths every row shares. Where counts would squeeze item names
     * below {@link #MIN_NAME}, the columns show only chances; each tooltip still has the counts.
     */
    private record Widths(int countSlot, int column, int chanceColumn) {
        private static final int MIN_NAME = 100;

        /** Right edges of the level columns, the room left for the item name, and the counts. */
        Columns at(int x, int width) {
            boolean counts = width - ICON - LEVELS.length * column - 6 >= MIN_NAME;
            int each = counts ? column : chanceColumn;
            int[] rights = new int[LEVELS.length];
            for (int i = 0; i < LEVELS.length; i++)
                rights[i] = x + width - 4 - (LEVELS.length - 1 - i) * each;
            return new Columns(
                    rights, width - ICON - LEVELS.length * each - 6, counts ? countSlot : -6);
        }
    }

    /** {@code countSlot} is -6 when counts are hidden, so chances end at the column's edge. */
    private record Columns(int[] rights, int nameWidth, int countSlot) {}

    /** Column labels; hovering explains what the numbers mean, so the table stays compact. */
    private static PocketList.Row headerRow(Font font, int screenWidth, Header header) {
        String note = note(header.estimated());
        return new PocketList.Row(
                        HEADER_HEIGHT,
                        (row, graphics, mouseX, mouseY, hovered, delta) ->
                                header.draw(
                                        graphics,
                                        font,
                                        screenWidth,
                                        row.getContentX(),
                                        row.getContentY() + 2,
                                        row.getContentWidth(),
                                        hovered,
                                        mouseX,
                                        mouseY))
                .withNarration(
                        Component.literal(
                                UiText.text("Columns: no Looting, then Looting III")
                                        + ". "
                                        + note))
                .withFocusKey(HEADER_KEY);
    }

    private static PocketList.Row dropRow(
            Font font,
            int screenWidth,
            SyncPayloads.LootDrop drop,
            boolean estimated,
            Widths widths) {
        String name = name(drop.item());
        String needs = requirements(drop.requirements());
        List<FormattedCharSequence> tooltip =
                details(font, screenWidth, drop.item(), needs, drop.odds(), estimated);
        var narration = new StringBuilder(name);
        if (!needs.isEmpty()) narration.append(". ").append(UiText.format("Needs: %s", needs));
        for (int i = 0; i < drop.odds().size(); i++)
            narration.append(". ").append(describe(i, drop.odds().get(i), estimated));
        return new PocketList.Row(
                        LINE,
                        (row, graphics, mouseX, mouseY, hovered, delta) -> {
                            int x = row.getContentX(), y = row.getContentY();
                            int width = row.getContentWidth();
                            int height = row.getContentHeight() - 1;
                            int middle = y + (height - 8) / 2;
                            var columns = widths.at(x, width);
                            PocketStyle.row(graphics, x, y, width, height, hovered, false);
                            graphics.item(drop.item(), x + 3, y + (height - 16) / 2);
                            int nameWidth = Math.max(0, columns.nameWidth());
                            // A star marks a drop with a condition; the tooltip says which.
                            int starWidth = needs.isEmpty() ? 0 : font.width(CONDITIONAL) + 2;
                            String shown = ellipsized(font, name, nameWidth - starWidth);
                            graphics.text(font, shown, x + ICON, middle, TEXT);
                            if (!needs.isEmpty() && starWidth <= nameWidth)
                                graphics.text(
                                        font,
                                        CONDITIONAL,
                                        x + ICON + font.width(shown) + 2,
                                        middle,
                                        AMBER);
                            // Each level: the chance, then how many in a muted slot after it.
                            for (int i = 0; i < LEVELS.length && i < drop.odds().size(); i++) {
                                var odds = drop.odds().get(i);
                                int right = columns.rights()[i];
                                int chanceRight = right - columns.countSlot() - 6;
                                String chance = percent(odds.chance(), estimated);
                                if (odds.chance() <= 0) {
                                    graphics.text(
                                            font,
                                            chance,
                                            chanceRight - font.width(chance),
                                            middle,
                                            PocketStyle.FAINT);
                                    continue;
                                }
                                graphics.text(
                                        font,
                                        chance,
                                        chanceRight - font.width(chance),
                                        middle,
                                        TEXT);
                                if (columns.countSlot() < 0) continue;
                                String count = count(odds);
                                graphics.text(
                                        font, count, right - font.width(count), middle, MUTED);
                            }
                            if (hovered)
                                graphics.setTooltipForNextFrame(font, tooltip, mouseX, mouseY);
                        })
                .withNarration(Component.literal(narration.toString()));
    }

    /** "×0–2": how many can drop at once. */
    private static String count(SyncPayloads.LootOdds odds) {
        return "×" + range(odds);
    }

    /**
     * The item as its own tooltip names it, what it needs, then each level's chance, count range
     * and average, with each column lined up.
     */
    private static List<FormattedCharSequence> details(
            Font font,
            int screenWidth,
            ItemStack stack,
            String needs,
            List<SyncPayloads.LootOdds> odds,
            boolean estimated) {
        var lines = new ArrayList<FormattedCharSequence>();
        lines.add(stack.getHoverName().getVisualOrderText());
        song(stack)
                .ifPresent(
                        song ->
                                lines.add(
                                        Component.literal(song)
                                                .withColor(MUTED)
                                                .getVisualOrderText()));
        if (!needs.isEmpty())
            lines.addAll(
                    font.split(
                            Component.literal(UiText.format("Needs: %s", needs)).withColor(AMBER),
                            Math.min(300, screenWidth - 24)));
        int count = Math.min(odds.size(), LEVELS.length);
        var table = new String[count + 1][];
        table[0] =
                new String[] {
                    "", UiText.text("Chance"), UiText.text("Count"), UiText.text("Average")
                };
        for (int i = 0; i < count; i++) {
            var level = odds.get(i);
            boolean possible = level.chance() > 0;
            table[i + 1] =
                    new String[] {
                        levelLabel(i),
                        percent(level.chance(), estimated),
                        possible ? range(level) : "—",
                        possible ? number(level.average()) : "—"
                    };
        }
        int[] widths = new int[4];
        for (String[] cells : table)
            for (int c = 0; c < cells.length; c++)
                widths[c] = Math.max(widths[c], font.width(cells[c]));
        // Level names on the left, numbers right-aligned, at least three spaces apart.
        int spacing = 3 * font.width(" ");
        for (int r = 0; r < table.length; r++) {
            String[] cells = table[r];
            var line = Component.literal(cells[0]).withColor(MUTED);
            int pending = widths[0] - font.width(cells[0]);
            for (int c = 1; c < cells.length; c++) {
                line.append(gap(font, pending + spacing + widths[c] - font.width(cells[c])));
                line.append(Component.literal(cells[c]).withColor(r == 0 ? MUTED : TEXT));
                pending = 0;
            }
            lines.add(line.getVisualOrderText());
        }
        return List.copyOf(lines);
    }

    /**
     * Blank space exactly {@code width} pixels wide. Bold adds one pixel to a space, so plain and
     * bold spaces together reach any width from three spaces up.
     */
    private static Component gap(Font font, int width) {
        int plain = font.width(" ");
        int bold = font.width(Component.literal(" ").withStyle(ChatFormatting.BOLD));
        // A resource-pack font could make either zero wide.
        for (int bolds = 0; bold > 0 && bolds * bold <= width; bolds++) {
            int rest = width - bolds * bold;
            if (plain > 0 && rest % plain == 0)
                return Component.literal(" ".repeat(rest / plain))
                        .append(
                                Component.literal(" ".repeat(bolds))
                                        .withStyle(ChatFormatting.BOLD));
        }
        return Component.literal(" ".repeat(Math.max(1, width / Math.max(1, plain))));
    }

    /**
     * The item's own name. Music discs all share theirs, so the song's title follows it, taken from
     * the "Artist - Title" line their tooltips show.
     */
    private static String name(ItemStack stack) {
        String name = stack.getHoverName().getString();
        return song(stack)
                .map(
                        song -> {
                            int split = song.indexOf(" - ");
                            return name
                                    + " ("
                                    + (split < 0 ? song : song.substring(split + 3))
                                    + ")";
                        })
                .orElse(name);
    }

    /** A music disc's song line, such as "C418 - 13". */
    private static Optional<String> song(ItemStack stack) {
        return JukeboxSong.fromStack(stack).map(song -> song.value().description().getString());
    }

    private static String ellipsized(Font font, String text, int width) {
        if (font.width(text) <= width) return text;
        if (width < font.width("…")) return "";
        return font.plainSubstrByWidth(text, width - font.width("…")) + "…";
    }

    /**
     * Any one way is enough; within a way, every part must hold. Parts every way shares are written
     * once at the end: "On fire or Fire Aspect weapon, Player kill".
     */
    static String requirements(List<List<SyncPayloads.LootCondition>> all) {
        // A way that needs everything another does adds nothing: "A, or A and B" is just "A".
        var ways = new ArrayList<List<SyncPayloads.LootCondition>>();
        for (var way : all)
            if (ways.stream().noneMatch(way::containsAll)) {
                ways.removeIf(kept -> kept.containsAll(way));
                ways.add(way);
            }
        if (ways.isEmpty()) return "";
        var shared =
                ways.getFirst().stream()
                        .filter(part -> ways.stream().allMatch(way -> way.contains(part)))
                        .toList();
        String alternatives =
                ways.stream()
                        .map(
                                way ->
                                        way.stream()
                                                .filter(part -> !shared.contains(part))
                                                .map(EncyclopediaDrops::condition)
                                                .collect(Collectors.joining(", ")))
                        .filter(text -> !text.isEmpty())
                        .distinct()
                        .collect(Collectors.joining(UiText.text(" or ")));
        String common =
                shared.stream().map(EncyclopediaDrops::condition).collect(Collectors.joining(", "));
        if (alternatives.isEmpty()) return common;
        return common.isEmpty() ? alternatives : alternatives + ", " + common;
    }

    static String condition(SyncPayloads.LootCondition condition) {
        return switch (condition.kind()) {
            case PLAYER_KILL -> UiText.text("Player kill");
            case KILLED_BY ->
                    UiText.format(
                            "Killed by %s", entityName(condition.value(), condition.detail()));
            case LIGHTNING -> UiText.text("Killed by lightning");
            case ON_FIRE -> UiText.text("On fire");
            case FIRE_WEAPON -> UiText.text("Fire Aspect weapon");
            case RIDING -> UiText.format("Riding %s", entityName(condition.value(), ""));
            case BABY -> UiText.text("Baby");
            case SIZE -> UiText.format("Size %s", condition.value());
            case CAPTAIN -> UiText.text("Raid captain");
            case COLOR ->
                    Component.translatable("color.minecraft." + condition.value()).getString();
            case NOT_SHEARED -> UiText.text("Not sheared");
            case OTHER -> UiText.text("Special condition");
        };
    }

    /** An entity type's name, a tag's readable path, and a variant such as a frog's in front. */
    private static String entityName(String id, String variant) {
        String name;
        if (id.startsWith("#")) name = readable(id.substring(1));
        else {
            Identifier parsed = Identifier.tryParse(id);
            name =
                    parsed == null
                            ? id
                            : BuiltInRegistries.ENTITY_TYPE
                                    .getOptional(parsed)
                                    .map(type -> type.getDescription().getString())
                                    .orElse(readable(id));
        }
        return variant.isEmpty() ? name : readable(variant) + " " + name;
    }

    /** {@code minecraft:warm} as "Warm", {@code skeletons} as "Skeletons". */
    private static String readable(String id) {
        String path = id.substring(id.indexOf(':') + 1).replace('_', ' ').replace('/', ' ');
        return path.isEmpty()
                ? id
                : path.substring(0, 1).toUpperCase(Locale.ROOT) + path.substring(1);
    }

    private static String levelLabel(int level) {
        return SyncPayloads.LOOTING[level] == 0
                ? UiText.text("No Looting")
                : UiText.format("Looting %s", LEVELS[level]);
    }

    private static String range(SyncPayloads.LootOdds odds) {
        return odds.min() == odds.max()
                ? Integer.toString(odds.max())
                : odds.min() + "–" + odds.max();
    }

    /** Everything about one level, for narration. */
    private static String describe(int level, SyncPayloads.LootOdds odds, boolean estimated) {
        String label = levelLabel(level);
        if (odds.chance() <= 0) return UiText.format("%s: never", label);
        return UiText.format(
                "%s: %s chance, %s items, %s on average",
                label, percent(odds.chance(), estimated), range(odds), number(odds.average()));
    }

    /** Whole percentages stay short; small chances keep the digits that tell them apart. */
    static String percent(float chance, boolean estimated) {
        if (chance <= 0) return "—";
        String prefix = estimated && chance < 1 ? "≈" : "";
        double percent = chance * 100.0;
        if (percent < 0.01) return prefix + "<0.01%";
        double rounded =
                percent < 1 ? Math.round(percent * 100) / 100.0 : Math.round(percent * 10) / 10.0;
        // Never round a possible miss up to a certainty.
        if (rounded >= 100 && chance < 1) rounded = 99.9;
        return prefix + MetricValue.format(rounded) + "%";
    }

    /** Two decimals; a small but possible amount never reads as none. */
    static String number(float value) {
        if (value > 0 && value < 0.005) return "<0.01";
        return MetricValue.format(Math.round(value * 100) / 100.0);
    }
}
