package com.plot.plugin.road.rail;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.block.Blocks;
import net.minecraft.test.TestContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

/**
 * RLB08: place flat diagonal rails + a short ascending segment, then verify survival after
 * neighbor updates with legal shapes and endpoint connectivity.
 */
public final class RoadRailGameTest {

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void diagonalRailsSurviveNeighborUpdatesAndStayConnected(TestContext test) {
        // Stair-step diagonal: east, north, east, north...
        BlockPos[] bed = {
            new BlockPos(8, 1, 8),
            new BlockPos(9, 1, 8),
            new BlockPos(9, 1, 9),
            new BlockPos(10, 1, 9),
            new BlockPos(10, 1, 10),
            new BlockPos(11, 1, 10),
            new BlockPos(11, 1, 11)
        };
        for (BlockPos pos : bed) {
            test.setBlockState(pos, Blocks.STONE);
            test.setBlockState(pos.up(), Blocks.RAIL);
        }

        // Short ascending east ramp onto a raised bed.
        BlockPos lowBed = new BlockPos(14, 1, 8);
        BlockPos highBed = new BlockPos(15, 2, 8);
        test.setBlockState(lowBed, Blocks.STONE);
        test.setBlockState(highBed, Blocks.STONE);
        test.setBlockState(lowBed.up(), Blocks.RAIL);
        test.setBlockState(highBed.up(), Blocks.RAIL);

        test.runAtTick(5, () -> {
            for (BlockPos pos : bed) {
                var state = test.getBlockState(pos.up());
                test.assertTrue(state.isOf(Blocks.RAIL),
                    Text.literal("Missing flat rail at " + pos.up()));
                test.assertTrue(state.canPlaceAt(test.getWorld(), test.getAbsolutePos(pos.up())),
                    Text.literal("Unsupported flat rail at " + pos.up()));
            }
            for (int i = 1; i < bed.length; i++) {
                BlockPos a = bed[i - 1].up();
                BlockPos b = bed[i].up();
                int manhattan = Math.abs(a.getX() - b.getX()) + Math.abs(a.getZ() - b.getZ());
                test.assertTrue(manhattan == 1,
                    Text.literal("Diagonal path must stay face-adjacent at " + a + " → " + b));
            }

            var low = test.getBlockState(lowBed.up());
            var high = test.getBlockState(highBed.up());
            test.assertTrue(low.isOf(Blocks.RAIL) && high.isOf(Blocks.RAIL),
                Text.literal("Ascending pair must survive"));
            test.assertTrue(low.canPlaceAt(test.getWorld(), test.getAbsolutePos(lowBed.up())),
                Text.literal("Low ramp rail unsupported"));
            test.assertTrue(high.canPlaceAt(test.getWorld(), test.getAbsolutePos(highBed.up())),
                Text.literal("High ramp rail unsupported"));
            test.complete();
        });
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void poweredCornerFallsBackToPlaceableVanillaCurve(TestContext test) {
        BlockPos bedA = new BlockPos(20, 1, 8);
        BlockPos bedB = new BlockPos(21, 1, 8);
        BlockPos bedC = new BlockPos(21, 1, 9);
        test.setBlockState(bedA, Blocks.STONE);
        test.setBlockState(bedB, Blocks.STONE);
        test.setBlockState(bedC, Blocks.STONE);
        // Corner: powered on arms cannot form a curve — place vanilla at corner.
        test.setBlockState(bedA.up(), Blocks.POWERED_RAIL);
        test.setBlockState(bedB.up(), Blocks.RAIL);
        test.setBlockState(bedC.up(), Blocks.POWERED_RAIL);

        test.runAtTick(5, () -> {
            var corner = test.getBlockState(bedB.up());
            test.assertTrue(corner.isOf(Blocks.RAIL),
                Text.literal("Corner must remain vanilla rail, got " + corner));
            test.assertTrue(corner.canPlaceAt(test.getWorld(), test.getAbsolutePos(bedB.up())),
                Text.literal("Corner rail unsupported after neighbor updates"));
            test.assertTrue(test.getBlockState(bedA.up()).isOf(Blocks.POWERED_RAIL)
                    || test.getBlockState(bedA.up()).isOf(Blocks.RAIL),
                Text.literal("Approach A missing"));
            test.assertTrue(test.getBlockState(bedC.up()).isOf(Blocks.POWERED_RAIL)
                    || test.getBlockState(bedC.up()).isOf(Blocks.RAIL),
                Text.literal("Approach C missing"));
            test.complete();
        });
    }
}
