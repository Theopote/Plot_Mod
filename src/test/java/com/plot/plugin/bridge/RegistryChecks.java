package com.plot.plugin.bridge;

import net.minecraft.util.math.BlockPos;

/** Standalone integration check. Requires a Fabric-accessible mapped Minecraft runtime. */
public final class RegistryChecks {
    public static void main(String[] args) {
        net.minecraft.SharedConstants.createGameVersion();
        net.minecraft.Bootstrap.initialize();
        for (String id : new String[]{"smooth_stone", "stone_bricks", "gray_concrete", "red_concrete", "oak_log[axis=x]", "oak_planks"}) {
            var state = BridgeSite.parse("minecraft:" + id);
            if (!BridgeSite.stable(state, null, BlockPos.ORIGIN)
                    || !BridgeSite.describe(state).equals("minecraft:" + id)) throw new AssertionError(id);
        }
        for (String id : new String[]{"air", "water", "sand", "chest", "wall_torch", "stone_slab", "oak_stairs"}) {
            if (BridgeSite.stable(BridgeSite.parse("minecraft:" + id), null, BlockPos.ORIGIN))
                throw new AssertionError(id);
        }
        for (String id : new String[]{"sand", "red_sand", "gravel"}) {
            var state = BridgeSite.parse("minecraft:" + id);
            if (BridgeSite.stable(state, null, BlockPos.ORIGIN)) throw new AssertionError("stable " + id);
            if (!BridgeSite.deckSurfaceMaterial(state, null, BlockPos.ORIGIN))
                throw new AssertionError("deck " + id);
            BridgeSite.verifyDeckMaterial("minecraft:" + id, null);
        }
        for (String id : new String[]{"missing_plot_block", "oak_log[axis=q]", "stone[unknown=true]"}) {
            try {
                BridgeSite.parse("minecraft:" + id);
                throw new AssertionError(id);
            } catch (IllegalArgumentException expected) {
                // Unknown IDs and properties must fail before any fallback.
            }
        }
    }
}
