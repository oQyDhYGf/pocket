package io.github.oqydhygf.pocket.client.scan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import io.github.oqydhygf.pocket.client.scan.BlockScanner.Bounds;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

class ScanCommandTest {
    private static final SimpleCommandExceptionType INVALID =
            new SimpleCommandExceptionType(Component.literal("invalid"));
    private static final Bounds BOUNDS = new Bounds(-12, 8, 4, 24, 64, 90);

    @Test
    void formatsBlockSelectorsAndBounds() {
        FakeResolver resolver = new FakeResolver();
        resolver.blocks.addAll(
                Set.of(
                        "minecraft:diamond_ore",
                        "minecraft:emerald_ore",
                        "modid:ruby_ore",
                        "minecraft:list"));

        assertEquals(
                "/pocket scan diamond_ore,emerald_ore -12 8 4 24 64 90",
                ScanCommand.build(
                        "minecraft:diamond_ore,minecraft:emerald_ore",
                        Set.of("minecraft:diamond_ore", "minecraft:emerald_ore"),
                        BOUNDS,
                        resolver));

        assertEquals(
                "/pocket scan modid:ruby_ore,minecraft:list -12 8 4 24 64 90",
                ScanCommand.build(
                        "modid:ruby_ore,minecraft:list",
                        Set.of("modid:ruby_ore", "minecraft:list"),
                        BOUNDS,
                        resolver));
    }

    @Test
    void preservesTagsAndImmovableStateFilterWhenUnmodified() {
        FakeResolver resolver = new FakeResolver();
        resolver.blocks.addAll(
                Set.of(
                        "minecraft:diamond_ore",
                        "minecraft:deepslate_diamond_ore",
                        "minecraft:obsidian",
                        "minecraft:piston",
                        "minecraft:emerald_ore"));
        resolver.tags.put(
                "#minecraft:diamond_ores",
                Set.of("minecraft:diamond_ore", "minecraft:deepslate_diamond_ore"));
        resolver.tags.put("#pocket:immovable", Set.of("minecraft:obsidian", "minecraft:piston"));

        assertEquals(
                "/pocket scan #diamond_ores -12 8 4 24 64 90",
                ScanCommand.build(
                        "#minecraft:diamond_ores",
                        Set.of("minecraft:diamond_ore", "minecraft:deepslate_diamond_ore"),
                        BOUNDS,
                        resolver));

        assertEquals(
                "/pocket scan #pocket:immovable -12 8 4 24 64 90",
                ScanCommand.build(
                        "#pocket:immovable",
                        Set.of("minecraft:obsidian", "minecraft:piston"),
                        BOUNDS,
                        resolver));

        assertEquals(
                "/pocket scan #pocket:immovable,piston -12 8 4 24 64 90",
                ScanCommand.build(
                        "#pocket:immovable,minecraft:piston",
                        Set.of("minecraft:obsidian", "minecraft:piston"),
                        BOUNDS,
                        resolver));
    }

    @Test
    void reflectsClearedBlockTypesWhileKeepingIntactTags() {
        FakeResolver resolver = new FakeResolver();
        resolver.blocks.addAll(
                Set.of(
                        "minecraft:diamond_ore",
                        "minecraft:deepslate_diamond_ore",
                        "minecraft:emerald_ore",
                        "minecraft:obsidian",
                        "minecraft:piston"));
        resolver.tags.put(
                "#minecraft:diamond_ores",
                Set.of("minecraft:diamond_ore", "minecraft:deepslate_diamond_ore"));
        resolver.tags.put("#pocket:immovable", Set.of("minecraft:obsidian", "minecraft:piston"));

        assertEquals(
                "/pocket scan emerald_ore -12 8 4 24 64 90",
                ScanCommand.build(
                        "minecraft:diamond_ore,minecraft:emerald_ore",
                        Set.of("minecraft:emerald_ore"),
                        BOUNDS,
                        resolver));

        assertEquals(
                "/pocket scan #diamond_ores -12 8 4 24 64 90",
                ScanCommand.build(
                        "#minecraft:diamond_ores,minecraft:emerald_ore",
                        Set.of("minecraft:diamond_ore", "minecraft:deepslate_diamond_ore"),
                        BOUNDS,
                        resolver));

        assertEquals(
                "/pocket scan emerald_ore,diamond_ore -12 8 4 24 64 90",
                ScanCommand.build(
                        "#minecraft:diamond_ores,minecraft:emerald_ore",
                        Set.of("minecraft:diamond_ore", "minecraft:emerald_ore"),
                        BOUNDS,
                        resolver));

        assertEquals(
                "/pocket scan #pocket:immovable -12 8 4 24 64 90",
                ScanCommand.build(
                        "#pocket:immovable,minecraft:emerald_ore",
                        Set.of("minecraft:obsidian", "minecraft:piston"),
                        BOUNDS,
                        resolver));

        assertEquals(
                "/pocket scan obsidian -12 8 4 24 64 90",
                ScanCommand.build(
                        "#pocket:immovable", Set.of("minecraft:obsidian"), BOUNDS, resolver));
    }

    @Test
    void neverWidensAStateFilteredBlockToAllItsStates() {
        FakeResolver resolver = new FakeResolver();
        resolver.blocks.addAll(
                Set.of("minecraft:obsidian", "minecraft:crying_obsidian", "minecraft:piston"));
        resolver.tags.put("#pocket:immovable", Set.copyOf(resolver.blocks));
        resolver.stateFiltered.add("minecraft:piston");

        assertNull(
                ScanCommand.build(
                        "#pocket:immovable",
                        Set.of("minecraft:crying_obsidian", "minecraft:piston"),
                        BOUNDS,
                        resolver),
                "Listing piston would also find retracted ones");
        assertEquals(
                "/pocket scan crying_obsidian,obsidian -12 8 4 24 64 90",
                ScanCommand.build(
                        "#pocket:immovable",
                        Set.of("minecraft:obsidian", "minecraft:crying_obsidian"),
                        BOUNDS,
                        resolver));
        assertEquals(
                "/pocket scan piston,crying_obsidian -12 8 4 24 64 90",
                ScanCommand.build(
                        "#pocket:immovable,minecraft:piston",
                        Set.of("minecraft:crying_obsidian", "minecraft:piston"),
                        BOUNDS,
                        resolver));
    }

    @Test
    void handlesMatchingEditedDeletedAndPartiallyClearedPresets() {
        FakeResolver resolver = new FakeResolver();
        resolver.blocks.addAll(
                Set.of(
                        "minecraft:diamond_ore",
                        "minecraft:deepslate_diamond_ore",
                        "minecraft:emerald_ore",
                        "minecraft:iron_ore"));
        resolver.tags.put(
                "#minecraft:diamond_ores",
                Set.of("minecraft:diamond_ore", "minecraft:deepslate_diamond_ore"));
        resolver.presets.put("valuables", "#minecraft:diamond_ores,minecraft:emerald_ore");
        resolver.presets.put("changed", "minecraft:iron_ore");

        assertEquals(
                "/pocket scan valuables -12 8 4 24 64 90",
                ScanCommand.build(
                        "valuables",
                        Set.of(
                                "minecraft:diamond_ore",
                                "minecraft:deepslate_diamond_ore",
                                "minecraft:emerald_ore"),
                        BOUNDS,
                        resolver));

        assertEquals(
                "/pocket scan #diamond_ores -12 8 4 24 64 90",
                ScanCommand.build(
                        "valuables",
                        Set.of("minecraft:diamond_ore", "minecraft:deepslate_diamond_ore"),
                        BOUNDS,
                        resolver));

        assertEquals(
                "/pocket scan deepslate_diamond_ore,diamond_ore,emerald_ore -12 8 4 24 64 90",
                ScanCommand.build(
                        "deleted_preset",
                        Set.of(
                                "minecraft:diamond_ore",
                                "minecraft:deepslate_diamond_ore",
                                "minecraft:emerald_ore"),
                        BOUNDS,
                        resolver));

        assertEquals(
                "/pocket scan diamond_ore,emerald_ore -12 8 4 24 64 90",
                ScanCommand.build(
                        "changed",
                        Set.of("minecraft:diamond_ore", "minecraft:emerald_ore"),
                        BOUNDS,
                        resolver));
    }

    @Test
    void handlesRemovedTagsAndNullResolver() {
        FakeResolver resolver = new FakeResolver();
        resolver.blocks.addAll(Set.of("minecraft:diamond_ore", "minecraft:emerald_ore"));

        assertEquals(
                "/pocket scan emerald_ore,diamond_ore -12 8 4 24 64 90",
                ScanCommand.build(
                        "#custom:removed,minecraft:emerald_ore",
                        Set.of("minecraft:diamond_ore", "minecraft:emerald_ore"),
                        BOUNDS,
                        resolver));

        assertNull(ScanCommand.build("removed:block", Set.of("removed:block"), BOUNDS, resolver));

        assertEquals(
                "/pocket scan diamond_ore,emerald_ore -12 8 4 24 64 90",
                ScanCommand.build(
                        "ignored",
                        Set.of("minecraft:diamond_ore", "minecraft:emerald_ore"),
                        BOUNDS,
                        null));
    }

    private static final class FakeResolver implements ScanCommand.Resolver {
        final Set<String> blocks = new LinkedHashSet<>();
        final Map<String, Set<String>> tags = new HashMap<>();

        /** Blocks a tag matches only in some of their states. */
        final Set<String> stateFiltered = new LinkedHashSet<>();

        final Map<String, String> presets = new HashMap<>();

        @Override
        public boolean knownBlock(String id) {
            return blocks.contains(id);
        }

        @Override
        public String presetExpression(String name) {
            return presets.get(name);
        }

        @Override
        public ScanCommand.Parsed parse(String query) throws CommandSyntaxException {
            Set<String> resolved = new LinkedHashSet<>();
            List<String> selectors = new ArrayList<>();
            for (String raw : query.split("[,\\s]+")) {
                if (raw.isEmpty()) continue;
                String canonical = canonical(raw);
                if (canonical.startsWith("#")) {
                    Set<String> members = tags.get(canonical);
                    if (members == null) throw INVALID.create();
                    resolved.addAll(members);
                } else if (blocks.contains(canonical)) {
                    resolved.add(canonical);
                } else {
                    throw INVALID.create();
                }
                if (!selectors.contains(canonical)) selectors.add(canonical);
            }
            if (selectors.isEmpty()) throw INVALID.create();
            Set<String> filtered = new LinkedHashSet<>(stateFiltered);
            filtered.retainAll(resolved);
            filtered.removeAll(selectors);
            return new ScanCommand.Parsed(Set.copyOf(resolved), List.copyOf(selectors), filtered);
        }

        private static String canonical(String raw) {
            if (raw.startsWith("#"))
                return raw.indexOf(':') >= 0 ? raw : "#minecraft:" + raw.substring(1);
            return raw.indexOf(':') >= 0 ? raw : "minecraft:" + raw;
        }
    }
}
