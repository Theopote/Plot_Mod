package com.plot.plugin.bridge;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.block.Blocks;
import net.minecraft.block.FluidBlock;
import net.minecraft.fluid.Fluids;
import net.minecraft.test.TestContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

/**
 * W344: real Minecraft fluid-state checks used by underwater pier classification.
 * Does not simulate fluids with a HashMap — reads ServerWorld block/fluid state.
 */
public final class BridgeUnderwaterGameTest {

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void w344_stillWaterSourceAndRiverbed(TestContext test) {
        BlockPos bed = new BlockPos(10, 3, 10);
        BlockPos water = bed.up();
        test.setBlockState(bed, Blocks.DIRT.getDefaultState());
        test.setBlockState(water, Blocks.WATER.getDefaultState());

        var bedState = test.getWorld().getBlockState(bed);
        var waterState = test.getWorld().getBlockState(water);
        test.assertTrue(bedState.isOf(Blocks.DIRT), Text.literal("Riverbed must remain dirt"));
        test.assertTrue(waterState.getBlock() instanceof FluidBlock,
            Text.literal("Still water must be a FluidBlock"));
        test.assertTrue(waterState.getFluidState().isStill(),
            Text.literal("Default water block must be a still source"));
        test.assertTrue(waterState.getFluidState().getFluid() == Fluids.WATER,
            Text.literal("Expected water fluid"));

        // Flowing water is not a still source — first underwater release must reject it.
        BlockPos flow = water.east();
        test.setBlockState(flow, Blocks.WATER.getDefaultState());
        // Neighbor update produces flowing adjacent cells in a real world; place explicit flowing.
        test.setBlockState(flow, Fluids.FLOWING_WATER.getDefaultState().getBlockState());
        var flowing = test.getWorld().getBlockState(flow);
        test.assertTrue(!flowing.getFluidState().isStill()
                || flowing.getFluidState().getFluid() == Fluids.FLOWING_WATER,
            Text.literal("Flowing water must not classify as a still source"));

        // Waterlogged blocks stay protected for v1.
        BlockPos logged = bed.west();
        test.setBlockState(logged, Blocks.OAK_STAIRS.getDefaultState());
        var stairs = test.getWorld().getBlockState(logged);
        test.setBlockState(logged, stairs.withIfExists(
            net.minecraft.state.property.Properties.WATERLOGGED, true));
        var waterlogged = test.getWorld().getBlockState(logged);
        test.assertTrue(!(waterlogged.getBlock() instanceof FluidBlock)
                && !waterlogged.getFluidState().isEmpty(),
            Text.literal("Waterlogged stairs must not be treated as a pure water source column"));

        // Lava remains protected.
        BlockPos lava = bed.north();
        test.setBlockState(lava, Blocks.LAVA.getDefaultState());
        test.assertTrue(test.getWorld().getBlockState(lava).getFluidState().getFluid() == Fluids.LAVA
                || test.getWorld().getBlockState(lava).getFluidState().getFluid() == Fluids.FLOWING_LAVA,
            Text.literal("Lava must remain a distinct fluid"));
    }
}
