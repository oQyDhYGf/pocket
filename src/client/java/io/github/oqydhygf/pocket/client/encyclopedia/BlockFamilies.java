package io.github.oqydhygf.pocket.client.encyclopedia;

import io.github.oqydhygf.pocket.client.mixin.ButtonBlockAccessor;
import io.github.oqydhygf.pocket.client.mixin.PressurePlateBlockAccessor;
import io.github.oqydhygf.pocket.text.UiText;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.HoneycombItem;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.AirBlock;
import net.minecraft.world.level.block.AttachedStemBlock;
import net.minecraft.world.level.block.BaseTorchBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BrushableBlock;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.CactusFlowerBlock;
import net.minecraft.world.level.block.CommandBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.EyeblossomBlock;
import net.minecraft.world.level.block.FlowerBedBlock;
import net.minecraft.world.level.block.FlowerBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.InfestedBlock;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.NetherFungusBlock;
import net.minecraft.world.level.block.NetherRootsBlock;
import net.minecraft.world.level.block.NyliumBlock;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.PressurePlateBlock;
import net.minecraft.world.level.block.ShelfBlock;
import net.minecraft.world.level.block.SkullBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.TallFlowerBlock;
import net.minecraft.world.level.block.WeatheringCopper;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.properties.BlockSetType;

/**
 * Families start from registry IDs and block types, then split until every member shows the same
 * properties. Members that match no other candidate stay ungrouped.
 */
public final class BlockFamilies {
    public record Family(String key, String label) {}

    private record Candidate(String key, String label) {}

    private static final Map<String, String> SUFFIXES = new LinkedHashMap<>();
    private static final Map<String, String> NAMED = new HashMap<>();
    // Qualifiers prefer material values, then the remaining metrics in schema order.
    private static final List<BlockMetric> QUALIFIERS =
            Stream.concat(
                            Stream.of(
                                    BlockMetric.HARDNESS,
                                    BlockMetric.BLAST_RESISTANCE,
                                    BlockMetric.FLAMMABLE),
                            Arrays.stream(BlockMetric.values()))
                    .filter(metric -> !metric.cosmetic())
                    .distinct()
                    .toList();

    static {
        SUFFIXES.put("_fence_gate", UiText.mark("Fence gates"));
        SUFFIXES.put("_hanging_sign", UiText.mark("Hanging signs"));
        SUFFIXES.put("_trapdoor", UiText.mark("Trapdoors"));
        SUFFIXES.put("_stairs", UiText.mark("Stairs"));
        SUFFIXES.put("_slab", UiText.mark("Slabs"));
        SUFFIXES.put("_wall", UiText.mark("Walls"));
        SUFFIXES.put("_door", UiText.mark("Doors"));
        SUFFIXES.put("_fence", UiText.mark("Fences"));
        SUFFIXES.put("_sapling", UiText.mark("Saplings"));
        SUFFIXES.put("_leaves", UiText.mark("Leaves"));
        SUFFIXES.put("_planks", UiText.mark("Planks"));
        SUFFIXES.put("_log", UiText.mark("Logs"));
        SUFFIXES.put("_wood", UiText.mark("Wood"));
        SUFFIXES.put("_hyphae", UiText.mark("Hyphae"));
        SUFFIXES.put("_sign", UiText.mark("Signs"));
        SUFFIXES.put("_froglight", UiText.mark("Froglights"));
        SUFFIXES.put("_wart_block", UiText.mark("Wart blocks"));
        SUFFIXES.put("_vines_plant", UiText.mark("Vine plants"));
        SUFFIXES.put("_vines", UiText.mark("Vines"));

        named(UiText.mark("Grass and ferns"), "short_grass", "fern", "short_dry_grass", "bush");
        named(UiText.mark("Tall grass and ferns"), "tall_grass", "large_fern", "tall_dry_grass");
        named(UiText.mark("Nether stems"), "crimson_stem", "warped_stem");
        named(
                UiText.mark("Mineral blocks"),
                "coal_block",
                "iron_block",
                "gold_block",
                "diamond_block",
                "emerald_block",
                "lapis_block",
                "redstone_block",
                "netherite_block");
    }

    private final BlockEncyclopedia index;
    private final Map<String, List<BlockEncyclopedia.Entry>> members = new HashMap<>();
    private final Map<Block, Candidate> candidates = new IdentityHashMap<>();
    private final Map<Block, Family> families = new IdentityHashMap<>();

    BlockFamilies(BlockEncyclopedia index) {
        this.index = index;
        for (var entry : index.entries()) {
            if (!index.variants().primary(entry).equals(entry)) continue;
            Candidate candidate = candidate(entry);
            candidates.put(entry.block(), candidate);
            members.computeIfAbsent(candidate.key(), key -> new ArrayList<>()).add(entry);
        }
    }

    /** The family of an entry's primary placement; computed per candidate on first use. */
    public Family of(BlockEncyclopedia.Entry entry) {
        var primary = index.variants().primary(entry);
        Family family = families.get(primary.block());
        if (family == null) {
            resolve(candidates.get(primary.block()));
            family = families.get(primary.block());
        }
        return family;
    }

    private void resolve(Candidate candidate) {
        var parts = new LinkedHashMap<List<Object>, List<BlockEncyclopedia.Entry>>();
        for (var entry : members.get(candidate.key()))
            parts.computeIfAbsent(signature(entry), key -> new ArrayList<>()).add(entry);
        var shared = parts.values().stream().filter(part -> part.size() > 1).toList();
        for (var part : parts.values()) {
            for (var entry : part) {
                Family family;
                if (part.size() == 1) family = new Family("block/" + entry.id(), entry.name());
                else if (shared.size() == 1)
                    family = new Family(candidate.key(), UiText.text(candidate.label()));
                else
                    family =
                            new Family(
                                    candidate.key() + "/" + shared.indexOf(part),
                                    qualified(candidate.label(), part, shared));
                families.put(entry.block(), family);
            }
        }
    }

    /**
     * The default state's displayed values, the state schema, and per-state values that need no
     * collision geometry. Complex shapes are prepared off the client thread, so grouping must not
     * build every state's report; the game tests audit all states instead.
     *
     * <p>{@code isSolid()} is deprecated with no replacement, but vanilla still decides cactus
     * obstruction and fluid flow with it, and the encyclopedia reports what depends on it, so
     * blocks that differ in it must not share a family.
     */
    @SuppressWarnings("deprecation")
    List<Object> signature(BlockEncyclopedia.Entry entry) {
        var report = index.report(entry.block().defaultBlockState());
        var values = new ArrayList<Object>();
        for (var metric : BlockMetric.values()) {
            // Map colors and note block sounds would split wool colors or weathering copper.
            if (metric.cosmetic()) continue;
            values.add(report.value(metric));
            values.add(report.note(metric));
        }
        for (var form : index.variants().forms(entry)) {
            form.block()
                    .getStateDefinition()
                    .getProperties()
                    .forEach(
                            property ->
                                    values.add(property.getName() + property.getPossibleValues()));
            for (var state : form.states())
                values.add(
                        List.of(
                                state.getLightEmission(),
                                state.getLightDampening(),
                                state.isSolid(),
                                state.isRandomlyTicking(),
                                state.getPistonPushReaction()));
        }
        return values;
    }

    /** Names each split by the fewest values that tell it apart from the other shared parts. */
    private String qualified(
            String label,
            List<BlockEncyclopedia.Entry> part,
            List<List<BlockEncyclopedia.Entry>> shared) {
        var own = index.report(part.getFirst().block().defaultBlockState());
        var others = new ArrayList<BlockReport>();
        for (var other : shared)
            if (other != part)
                others.add(index.report(other.getFirst().block().defaultBlockState()));
        var chosen = new ArrayList<BlockMetric>();
        while (!others.isEmpty()) {
            BlockMetric best = null;
            long separated = 0;
            for (var metric : QUALIFIERS) {
                long count =
                        others.stream()
                                .filter(other -> !other.value(metric).equals(own.value(metric)))
                                .count();
                if (count > separated) {
                    best = metric;
                    separated = count;
                }
            }
            if (best == null)
                return UiText.format("%s (%s)", UiText.text(label), shared.indexOf(part) + 1);
            BlockMetric metric = best;
            chosen.add(metric);
            others.removeIf(other -> !other.value(metric).equals(own.value(metric)));
        }
        return UiText.format(
                "%s (%s)",
                UiText.text(label),
                chosen.stream()
                        .sorted(Comparator.comparingInt(QUALIFIERS::indexOf))
                        .map(metric -> qualifier(metric, own.value(metric)))
                        .collect(Collectors.joining(", ")));
    }

    /** Short qualifier labels so split families stay distinguishable inside narrow columns. */
    private static String qualifier(BlockMetric metric, MetricValue value) {
        return switch (metric) {
            case FLAMMABLE -> UiText.text(value.yes() ? "flammable" : "fireproof");
            case IGNITED_BY_LAVA -> UiText.text(value.yes() ? "lava-ignited" : "no lava fire");
            case HARDNESS -> UiText.format("hardness %s", value.display());
            case BLAST_RESISTANCE -> UiText.format("blast %s", value.display());
            case LIGHT -> UiText.format("light %s", value.display());
            default -> UiText.format("%s: %s", metric.label(), value.display());
        };
    }

    private static void named(String label, String... paths) {
        for (String path : paths) NAMED.put(path, label);
    }

    private static Candidate candidate(BlockEncyclopedia.Entry entry) {
        Block block = entry.block();
        Identifier id = BuiltInRegistries.BLOCK.getKey(block);
        String path = id.getPath();
        String prefix = id.getNamespace() + ":family/";

        // Each copper line is one family; waxing and full oxidation stop weathering ticks.
        Block unwaxed = HoneycombItem.WAX_OFF_BY_BLOCK.get().getOrDefault(block, block);
        if (unwaxed instanceof WeatheringCopper) {
            Block first = WeatheringCopper.getFirst(unwaxed);
            String line = BuiltInRegistries.BLOCK.getKey(first).toString();
            if (unwaxed == block)
                return new Candidate(prefix + "copper/" + line, first.getName().getString());
            Block waxed = HoneycombItem.WAXABLES.get().getOrDefault(first, block);
            return new Candidate(prefix + "waxed_copper/" + line, waxed.getName().getString());
        }

        String type = typeFamily(block);
        if (type != null) return new Candidate(prefix + type, type);
        if (NAMED.containsKey(path))
            return new Candidate(prefix + NAMED.get(path), NAMED.get(path));
        if (path.contains("coral")) {
            String kind =
                    path.endsWith("_coral_block")
                            ? path.startsWith("dead_")
                                    ? UiText.mark("Dead coral blocks")
                                    : UiText.mark("Coral blocks")
                            : path.endsWith("_coral_fan")
                                    ? path.startsWith("dead_")
                                            ? UiText.mark("Dead coral fans")
                                            : UiText.mark("Coral fans")
                                    : path.startsWith("dead_")
                                            ? UiText.mark("Dead corals")
                                            : UiText.mark("Corals");
            return new Candidate(prefix + kind, kind);
        }
        if (path.endsWith("_ore")) {
            String ores =
                    path.startsWith("deepslate_")
                            ? UiText.mark("Deepslate ores")
                            : UiText.mark("Ores");
            return new Candidate(prefix + ores, ores);
        }
        if (path.startsWith("raw_") && path.endsWith("_block"))
            return new Candidate(prefix + "raw_blocks", UiText.mark("Raw ore blocks"));
        if (path.matches("stripped_(crimson|warped)_stem"))
            return new Candidate(prefix + NAMED.get("crimson_stem"), NAMED.get("crimson_stem"));

        for (var suffix : SUFFIXES.entrySet())
            if (path.endsWith(suffix.getKey()))
                return new Candidate(prefix + suffix.getKey(), suffix.getValue());

        String plain = withoutColor(path);
        if (!plain.equals(path)
                || List.of("terracotta", "shulker_box", "candle", "candle_cake").contains(path))
            return new Candidate(prefix + plain, label(id.getNamespace(), plain, entry.name()));

        String base =
                path.replaceFirst("^(stripped_|flowering_)", "")
                        .replace("_red_sandstone", "_sandstone");
        if (base.endsWith("anvil")) base = "anvil";
        return new Candidate(prefix + base, label(id.getNamespace(), base, entry.name()));
    }

    private static String typeFamily(Block block) {
        if (block instanceof FlowerPotBlock pot)
            return pot.getPotted() instanceof EyeblossomBlock
                    ? UiText.mark("Potted eyeblossoms")
                    : UiText.mark("Flower pots");
        if (block instanceof EyeblossomBlock) return UiText.mark("Eyeblossoms");
        if (block instanceof TallFlowerBlock) return UiText.mark("Tall flowers");
        if (block instanceof FlowerBedBlock) return UiText.mark("Flower beds");
        if (block instanceof FlowerBlock || block instanceof CactusFlowerBlock)
            return UiText.mark("Flowers");
        if (block instanceof LayeredCauldronBlock) return UiText.mark("Filled cauldrons");
        if (block instanceof ButtonBlock button)
            return ((ButtonBlockAccessor) button)
                            .pocket$blockSetType()
                            .canButtonBeActivatedByArrows()
                    ? UiText.mark("Wooden buttons")
                    : UiText.mark("Stone buttons");
        if (block instanceof PressurePlateBlock plate)
            return ((PressurePlateBlockAccessor) plate)
                                    .pocket$blockSetType()
                                    .pressurePlateSensitivity()
                            == BlockSetType.PressurePlateSensitivity.EVERYTHING
                    ? UiText.mark("Wooden pressure plates")
                    : UiText.mark("Stone pressure plates");
        if (block instanceof BaseTorchBlock) return UiText.mark("Torches");
        if (block instanceof SkullBlock) return UiText.mark("Heads and skulls");
        if (block instanceof ShelfBlock) return UiText.mark("Shelves");
        if (block instanceof CropBlock) return UiText.mark("Crops");
        if (block instanceof StemBlock) return UiText.mark("Melon and pumpkin stems");
        if (block instanceof AttachedStemBlock) return UiText.mark("Attached stems");
        if (block instanceof InfestedBlock) return UiText.mark("Infested blocks");
        if (block instanceof CommandBlock) return UiText.mark("Command blocks");
        if (block instanceof PoweredRailBlock) return UiText.mark("Powered and activator rails");
        if (block instanceof AbstractFurnaceBlock) return UiText.mark("Furnaces");
        if (block instanceof PistonBaseBlock) return UiText.mark("Pistons");
        if (block instanceof DispenserBlock) return UiText.mark("Dispensers and droppers");
        if (block instanceof BrushableBlock) return UiText.mark("Suspicious blocks");
        if (block instanceof AirBlock) return UiText.mark("Air");
        if (block instanceof NyliumBlock) return UiText.mark("Nylium");
        if (block instanceof NetherFungusBlock) return UiText.mark("Fungi");
        if (block instanceof NetherRootsBlock) return UiText.mark("Nether roots");
        return null;
    }

    private static String withoutColor(String path) {
        for (DyeColor color : DyeColor.values()) {
            String prefix = color.getName() + "_";
            if (path.startsWith(prefix)) return path.substring(prefix.length());
        }
        return path;
    }

    private static String label(String namespace, String path, String fallback) {
        // Prefer the running registry's translated base name, including modded blocks.
        var base =
                BuiltInRegistries.BLOCK.getOptional(
                        Identifier.fromNamespaceAndPath(namespace, path));
        if (base.isPresent()) return base.get().getName().getString();
        return switch (path) {
            case "wool" -> UiText.mark("Wool");
            case "carpet" -> UiText.mark("Carpets");
            case "concrete" -> UiText.mark("Concrete");
            case "concrete_powder" -> UiText.mark("Concrete powder");
            case "glazed_terracotta" -> UiText.mark("Glazed terracotta");
            case "stained_glass" -> UiText.mark("Stained glass");
            case "stained_glass_pane" -> UiText.mark("Stained glass panes");
            case "bed" -> UiText.mark("Beds");
            case "banner" -> UiText.mark("Banners");
            case "mushroom" -> UiText.mark("Mushrooms");
            case "mushroom_block" -> UiText.mark("Mushroom blocks");
            default -> fallback;
        };
    }
}
