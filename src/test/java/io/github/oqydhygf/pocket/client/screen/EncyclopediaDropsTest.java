package io.github.oqydhygf.pocket.client.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.oqydhygf.pocket.sync.SyncPayloads.LootCondition;
import io.github.oqydhygf.pocket.sync.SyncPayloads.LootCondition.Kind;
import java.util.List;
import org.junit.jupiter.api.Test;

class EncyclopediaDropsTest {
    private static final LootCondition PLAYER = LootCondition.of(Kind.PLAYER_KILL);
    private static final LootCondition FIRE = LootCondition.of(Kind.ON_FIRE);
    private static final LootCondition WEAPON = LootCondition.of(Kind.FIRE_WEAPON);
    private static final LootCondition BABY = LootCondition.of(Kind.BABY);

    @Test
    void partsOfOneWayAreAllNeeded() {
        assertEquals(
                "Player kill, Baby",
                EncyclopediaDrops.requirements(List.of(List.of(PLAYER, BABY))));
    }

    @Test
    void sharedPartsFollowTheAlternatives() {
        assertEquals(
                "On fire or Fire Aspect weapon, Player kill",
                EncyclopediaDrops.requirements(
                        List.of(List.of(FIRE, PLAYER), List.of(WEAPON, PLAYER))));
    }

    @Test
    void aWayNeedingMoreThanAnotherAddsNothing() {
        assertEquals(
                "Player kill",
                EncyclopediaDrops.requirements(List.of(List.of(PLAYER), List.of(PLAYER, BABY))));
        assertEquals(
                "Player kill",
                EncyclopediaDrops.requirements(List.of(List.of(PLAYER, BABY), List.of(PLAYER))));
    }

    @Test
    void smallAveragesNeverReadAsNone() {
        assertEquals("<0.01", EncyclopediaDrops.number(0.0005f));
        assertEquals("0", EncyclopediaDrops.number(0));
        assertEquals("1.5", EncyclopediaDrops.number(1.5f));
    }
}
