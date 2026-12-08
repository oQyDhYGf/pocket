package io.github.oqydhygf.pocket.client.command;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class SummonOptionsTest {
    @Test
    void giveLeavesOutACountOfOne() {
        assertEquals("give @s diamond", SummonOptions.give("@s", "diamond", 1));
        assertEquals("give @a stone 64", SummonOptions.give("@a", "stone", 64));
    }
}
