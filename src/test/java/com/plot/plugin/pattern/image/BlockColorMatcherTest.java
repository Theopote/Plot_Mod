package com.plot.plugin.pattern.image;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockColorMatcherTest {

    @Test
    void nearestBlockUsesCatalogColors() {
        BlockColorMatcher matcher = new BlockColorMatcher(List.of(
            "minecraft:quartz_block",
            "minecraft:blackstone",
            "minecraft:orange_terracotta"
        ));

        assertEquals("minecraft:quartz_block", matcher.nearestBlock(236, 239, 241));
        assertEquals("minecraft:blackstone", matcher.nearestBlock(20, 20, 20));
        assertEquals("minecraft:orange_terracotta", matcher.nearestBlock(164, 87, 41));
    }

    @Test
    void emptyPaletteFallsBackToStone() {
        BlockColorMatcher matcher = new BlockColorMatcher(List.of());
        assertEquals("minecraft:stone", matcher.nearestBlock(128, 128, 128));
        assertEquals(0, matcher.paletteSize());
    }

    @Test
    void defaultMatcherUsesAutomaticBlockColorCatalog() {
        BlockColorMatcher matcher = new BlockColorMatcher();
        assertTrue(matcher.paletteSize() > 0);
        assertEquals("minecraft:quartz_block", matcher.nearestBlock(236, 239, 241));
    }

    @Test
    void defaultMatcherExcludesNonPavingBlocks() {
        BlockColorMatcher matcher = new BlockColorMatcher();
        String matched = matcher.nearestBlock(160, 130, 110);
        assertTrue(com.plot.core.material.BlockColorRegistry.pavingSafeBlockIds().contains(matched));
        assertTrue(!matched.endsWith("_slab") && !matched.endsWith("_wall")
            && !matched.endsWith("_torch") && !matched.endsWith("_lantern")
            && !matched.endsWith("_campfire"));
    }
}
