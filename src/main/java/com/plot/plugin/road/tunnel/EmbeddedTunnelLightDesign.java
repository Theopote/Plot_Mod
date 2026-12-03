package com.plot.plugin.road.tunnel;

import com.plot.core.block.BlockSpec;

import java.util.Locale;

/**
 * TFB03: explicit design authorization record for an EMBEDDED tunnel light replacing
 * an inner-face structural lining cell. Binds owner, authorized light material, and
 * fallback structural lining material so stale or unrelated DECORATIVE blocks cannot
 * masquerade as legal lining substitutes.
 */
public record EmbeddedTunnelLightDesign(
        String ownerId,
        String lightMaterial,
        String fallbackLiningMaterial) {

    public EmbeddedTunnelLightDesign {
        ownerId = ownerId != null ? ownerId : "";
        lightMaterial = lightMaterial != null ? lightMaterial.trim() : "";
        fallbackLiningMaterial = fallbackLiningMaterial != null && !fallbackLiningMaterial.isBlank()
            ? fallbackLiningMaterial.trim()
            : "minecraft:stone_bricks";
    }

    /**
     * Checks whether an actual placed block matches this design's authorized light material.
     * Compares normalized BlockSpec arguments when properties exist, or canonical block IDs
     * when the design did not pin specific properties.
     */
    public boolean matchesPlacedMaterial(String actualBlockId) {
        if (actualBlockId == null || actualBlockId.isBlank() || lightMaterial.isBlank()) {
            return false;
        }
        BlockSpec expected = BlockSpec.parse(lightMaterial);
        BlockSpec actual = BlockSpec.parse(actualBlockId);
        if (!expected.blockId().equalsIgnoreCase(actual.blockId())) {
            return false;
        }
        if (!expected.hasProperties()) {
            return true;
        }
        return expected.toSetBlockArgument().equalsIgnoreCase(actual.toSetBlockArgument())
            || actual.properties().entrySet().containsAll(expected.properties().entrySet());
    }

    public String normalizedLightId() {
        return BlockSpec.parse(lightMaterial).blockId().toLowerCase(Locale.ROOT);
    }
}
