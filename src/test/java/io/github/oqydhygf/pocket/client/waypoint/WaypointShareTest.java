package io.github.oqydhygf.pocket.client.waypoint;

import static org.junit.jupiter.api.Assertions.*;

import io.github.oqydhygf.pocket.waypoint.Waypoint;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.objects.AtlasSprite;
import net.minecraft.network.chat.contents.objects.PlayerSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.util.StringUtil;
import net.minecraft.world.item.component.ResolvableProfile;
import org.junit.jupiter.api.Test;

final class WaypointShareTest {
    @Test
    void sharedTextParsesBack() {
        Waypoint base =
                Waypoint.create("Base \"camp\"", "minecraft:the_nether", 100, 64, -200, 0xFF5AB0F0);
        String text = "<Steve> come here " + WaypointShare.format(base) + " now";
        List<WaypointShare.Found> found = WaypointShare.find(text);
        assertEquals(1, found.size());
        WaypointShare.Found f = found.getFirst();
        assertEquals("Base 'camp'", f.name());
        assertEquals(100, f.x());
        assertEquals(64, f.y());
        assertEquals(-200, f.z());
        assertEquals("minecraft:the_nether", f.dimension());
        assertEquals(WaypointShare.format(base), text.substring(f.start(), f.end()));
    }

    @Test
    void shareWithoutNameOrDimension() {
        List<WaypointShare.Found> found = WaypointShare.find("[x:-5, y:70, z:12]");
        assertEquals(1, found.size());
        assertEquals("Shared waypoint", found.getFirst().name());
        assertNull(found.getFirst().dimension());
    }

    @Test
    void positionsOutsideTheWorldStayPlainText() {
        assertTrue(WaypointShare.find("[x:30000001, y:64, z:0]").isEmpty());
        assertTrue(WaypointShare.find("[x:0, y:64, z:-99999999]").isEmpty());
        assertTrue(WaypointShare.find("[x:0, y:99999, z:0]").isEmpty());
        assertEquals(1, WaypointShare.find("[x:30000000, y:-20000, z:-30000000]").size());
    }

    @Test
    void sharedDimensionsMustBeValidIds() {
        assertTrue(WaypointShare.find("[x:1, y:2, z:3, dim:minecraft:../../config]").isEmpty());
        assertTrue(WaypointShare.find("[x:1, y:2, z:3, dim:..:x]").isEmpty());
    }

    @Test
    void plainChatIsLeftAlone() {
        assertTrue(WaypointShare.find("max:3 fix:2 [x: y: z:]").isEmpty());
        Component plain = Component.literal("max:3 fix:2");
        assertSame(plain, WaypointShare.link(plain));
    }

    @Test
    void severalWaypointsInOneMessage() {
        String text = "a [x:1, y:2, z:3] b [name:\"B\", x:4, y:5, z:6] c [x:7, y:8, z:9]";
        List<WaypointShare.Found> found = WaypointShare.find(text);
        assertEquals(List.of(1, 4, 7), found.stream().map(WaypointShare.Found::x).toList());
        Component linked = WaypointShare.link(Component.literal(text));
        assertEquals(
                "a [\u2691 1, 2, 3] b [\u2691 B \u00B7 4, 5, 6] c [\u2691 7, 8, 9]",
                linked.getString());
        assertEquals(
                List.of(1, 4, 7),
                parts(linked).stream()
                        .map(Part::payload)
                        .filter(p -> p != null)
                        .distinct()
                        .map(p -> p.getIntOr("x", 0))
                        .toList());
    }

    @Test
    void chipShowsNameDimensionAndPosition() {
        Waypoint base = Waypoint.create("Base", "minecraft:the_nether", 100, 64, -200, 0);
        Component linked = WaypointShare.link(Component.literal(WaypointShare.format(base)));
        assertEquals("[\u2691 Base \u00B7 100, 64, -200 \u00B7 The Nether]", linked.getString());
        List<Part> parts = parts(linked);
        assertTrue(parts.stream().allMatch(p -> p.payload() != null), "Every part is clickable");
        assertTrue(
                parts.stream().allMatch(p -> p.style().getHoverEvent() != null),
                "Every part shows what it adds");
        assertEquals("minecraft:the_nether", parts.getFirst().payload().getStringOr("dim", ""));
    }

    @Test
    void linkSpanningStyledSegmentsKeepsEachStyle() {
        Component message =
                Component.empty()
                        .append(
                                Component.literal("<Alex> at [x:1, y:2")
                                        .withStyle(ChatFormatting.RED))
                        .append(Component.literal(", z:3] ok").withStyle(ChatFormatting.BOLD));
        Component linked = WaypointShare.link(message);
        assertEquals("<Alex> at [\u2691 1, 2, 3] ok", linked.getString());

        List<Part> parts = parts(linked);
        List<Part> links = parts.stream().filter(p -> p.payload() != null).toList();
        assertEquals("[\u2691 1, 2, 3]", String.join("", links.stream().map(Part::text).toList()));
        assertTrue(
                links.stream().noneMatch(p -> p.style().isBold()),
                "The chip is styled as the message was where it starts");
        assertEquals(1, links.stream().map(Part::payload).distinct().count());
        List<Part> plain = parts.stream().filter(p -> p.payload() == null).toList();
        assertEquals(List.of("<Alex> at ", " ok"), plain.stream().map(Part::text).toList());
        assertEquals(0xFF5555, plain.getFirst().style().getColor().getValue());
        assertTrue(plain.getLast().style().isBold(), "The rest keeps its own style");
    }

    @Test
    void chipLandsWhereItIsInLinesWithIcons() {
        Component message =
                Component.empty()
                        .append(
                                Component.object(
                                        new PlayerSprite(
                                                ResolvableProfile.createUnresolved("Alex"), true)))
                        .append(Component.literal(" <Alex> at "))
                        .append(
                                Component.object(
                                        new AtlasSprite(
                                                AtlasSprite.DEFAULT_ATLAS,
                                                Identifier.withDefaultNamespace("stone"))))
                        .append(Component.literal(" [x:1, y:2, z:3] ok"));
        Component linked = WaypointShare.link(message);
        List<Part> parts = parts(linked);
        assertEquals(
                "\uFFFC <Alex> at \uFFFC [\u2691 1, 2, 3] ok",
                String.join("", parts.stream().map(Part::text).toList()));
        List<Part> links = parts.stream().filter(p -> p.payload() != null).toList();
        assertEquals("[\u2691 1, 2, 3]", String.join("", links.stream().map(Part::text).toList()));
        assertEquals(
                List.of(" <Alex> at ", " ", " ok"),
                parts.stream()
                        .filter(p -> p.payload() == null && !p.text().equals("\uFFFC"))
                        .map(Part::text)
                        .toList());
    }

    @Test
    void clickPayloadKeepsAValidWaypoint() {
        CompoundTag payload = new CompoundTag();
        payload.putString("name", "Base");
        payload.putInt("x", 100);
        payload.putInt("y", 64);
        payload.putInt("z", -200);
        payload.putString("dim", "the_nether");
        payload.putInt("color", 0x123456);
        Waypoint w = WaypointShare.fromPayload(payload, "minecraft:overworld", 70, 0xFFE5686B);
        assertNotNull(w);
        assertEquals("Base", w.name());
        assertEquals("minecraft:the_nether", w.dimension());
        assertEquals(List.of(100, 64, -200), List.of(w.x(), w.y(), w.z()));
        assertEquals(0xFF123456, w.color(), "Colors are made opaque");

        payload.putInt("color", 0);
        w = WaypointShare.fromPayload(payload, "minecraft:overworld", 70, 0xFFE5686B);
        assertEquals(0xFF000000, w.color(), "Black is a color too");
    }

    @Test
    void clickPayloadFillsInWhatIsMissing() {
        CompoundTag payload = new CompoundTag();
        payload.putInt("x", 1);
        payload.putInt("z", 2);
        Waypoint w = WaypointShare.fromPayload(payload, "minecraft:overworld", 70, 0xFFE5686B);
        assertNotNull(w);
        assertEquals("Shared waypoint", w.name());
        assertEquals("minecraft:overworld", w.dimension());
        assertEquals(70, w.y());
        assertEquals(0xFFE5686B, w.color());

        CompoundTag noX = new CompoundTag();
        noX.putInt("z", 2);
        assertNull(WaypointShare.fromPayload(noX, "minecraft:overworld", 70, 0));
    }

    @Test
    void clickPayloadRefusesCommandsAndPaths() {
        for (String dim :
                List.of(
                        "minecraft:overworld run kick @a[name=!Eve] x",
                        "minecraft:../../config",
                        "..:overworld",
                        "Minecraft:Overworld",
                        "")) {
            CompoundTag payload = new CompoundTag();
            payload.putInt("x", 1);
            payload.putInt("z", 2);
            payload.putString("dim", dim);
            assertNull(WaypointShare.fromPayload(payload, "minecraft:overworld", 64, 0), dim);
        }
        CompoundTag wrongType = new CompoundTag();
        wrongType.putInt("x", 1);
        wrongType.putInt("z", 2);
        wrongType.putInt("dim", 5);
        assertNull(WaypointShare.fromPayload(wrongType, "minecraft:overworld", 64, 0));
    }

    @Test
    void clickPayloadIsKeptInsideTheWorld() {
        CompoundTag payload = new CompoundTag();
        payload.putString("name", "n".repeat(10_000));
        payload.putInt("x", Integer.MIN_VALUE);
        payload.putInt("y", 99_999_999);
        payload.putInt("z", 99_999_999);
        Waypoint w = WaypointShare.fromPayload(payload, "minecraft:overworld", 64, 0);
        assertNotNull(w);
        assertEquals(-Waypoint.MAX_HORIZONTAL, w.x());
        assertEquals(Waypoint.MAX_VERTICAL, w.y());
        assertEquals(Waypoint.MAX_HORIZONTAL, w.z());
        assertEquals(48, w.name().length());
        assertTrue(Waypoint.inWorld(w.x(), w.y(), w.z()));
    }

    @Test
    void waypointNamesAreTrimmedAndBounded() {
        Waypoint w =
                Waypoint.create(
                        "  " + "n".repeat(80) + "  ", "minecraft:overworld", 0, 0, 0, 0x123456);
        assertEquals(48, w.name().length());
        assertEquals(0xFF123456, w.color());
        assertEquals("Waypoint", Waypoint.create(" ", "d", 0, 0, 0, 0).name());
    }

    @Test
    void waypointNamesDropCharactersChatRefuses() {
        assertEquals("Base", Waypoint.create("§cBa\u0000s\u007Fe\n", "d", 0, 0, 0, 0).name());
        assertEquals("Waypoint", Waypoint.create("§\t\u0001", "d", 0, 0, 0, 0).name());
        assertEquals("Café ✦ 基地", Waypoint.create("Café ✦ 基地", "d", 0, 0, 0, 0).name());

        CompoundTag payload = new CompoundTag();
        payload.putString("name", "Trap§");
        payload.putInt("x", 1);
        payload.putInt("z", 2);
        Waypoint linked = WaypointShare.fromPayload(payload, "minecraft:overworld", 64, 0);
        assertNotNull(linked);
        assertEquals("Trap", linked.name());
        String shared = WaypointShare.format(linked);
        assertTrue(shared.chars().allMatch(StringUtil::isAllowedChatCharacter), shared);
    }

    @Test
    void longNamesDoNotSplitASurrogatePair() {
        String name = "n".repeat(47) + "😀";
        assertEquals("n".repeat(47), Waypoint.create(name, "d", 0, 0, 0, 0).name());
    }

    @Test
    void worldLimitsHoldForExtremeValues() {
        assertTrue(Waypoint.inWorld(30_000_000, 20_000, -30_000_000));
        assertFalse(Waypoint.inWorld(Integer.MIN_VALUE, 0, 0));
        assertFalse(Waypoint.inWorld(0, Integer.MIN_VALUE, 0));
        assertFalse(Waypoint.inWorld(0, 0, 30_000_001));
    }

    private record Part(String text, Style style, CompoundTag payload) {}

    private static List<Part> parts(Component component) {
        List<Part> parts = new ArrayList<>();
        component.visit(
                (style, text) -> {
                    CompoundTag payload =
                            style.getClickEvent() instanceof ClickEvent.Custom custom
                                            && custom.payload().orElse(null)
                                                    instanceof CompoundTag tag
                                    ? tag
                                    : null;
                    if (!text.isEmpty()) parts.add(new Part(text, style, payload));
                    return Optional.empty();
                },
                Style.EMPTY);
        return parts;
    }
}
