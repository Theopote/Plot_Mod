package com.plot.plugin.road.lamp;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.plot.core.block.BlockSpec;
import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.pipeline.marking.RoadRailPlacementPass;
import com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver;
import com.plot.plugin.road.solid.RoadGenerationResult;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.command.argument.BlockArgumentParser;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.test.TestContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * RLC08: apply Plot_Mod rail placement resolution, write the resulting block specs into the world,
 * then assert real Minecraft shapes / materials after neighbor updates.
 */
public final class RoadRailGameTest {

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void resolvedDiagonalShapesSurviveNeighborUpdates(TestContext test) throws CommandSyntaxException {
        RoadGenerationResult result = stairDiagonal("minecraft:rail");
        RoadRailPlacementPass.apply(result, true);
        Map<BlockPos, String> rails = railSpecs(result);
        Map<BlockPos, BlockArgumentParser.BlockResult> placed =
            writeRails(test, rails, new BlockPos(8, 1, 8));

        test.runAtTick(5, () -> {
            int survived = 0;
            for (BlockPos pos : placed.keySet()) {
                var actual = test.getBlockState(pos);
                test.assertTrue(actual.isOf(Blocks.RAIL), Text.literal("Missing rail at " + pos));
                test.assertTrue(actual.canPlaceAt(test.getWorld(), test.getAbsolutePos(pos)),
                    Text.literal("Unsupported rail at " + pos));
                survived++;
            }
            test.assertTrue(survived >= 4, Text.literal("Expected rails to survive, got " + survived));
            test.complete();
        });
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void placementPassFallsBackPoweredCurvesInWorld(TestContext test) throws CommandSyntaxException {
        RoadGenerationResult result = stairDiagonal("minecraft:powered_rail");
        RoadRailPlacementPass.apply(result, true);
        Map<BlockPos, String> rails = railSpecs(result);

        boolean sawVanillaCurveSpec = false;
        boolean sawPowered = false;
        for (String spec : rails.values()) {
            BlockSpec parsed = BlockSpec.parse(spec);
            String shape = parsed.property("shape");
            if ("minecraft:rail".equals(parsed.blockId())
                    && shape != null
                    && (shape.equals("north_east") || shape.equals("north_west")
                    || shape.equals("south_east") || shape.equals("south_west"))) {
                sawVanillaCurveSpec = true;
            }
            if ("minecraft:powered_rail".equals(parsed.blockId())) {
                sawPowered = true;
            }
        }
        test.assertTrue(sawVanillaCurveSpec,
            Text.literal("PlacementPass must emit vanilla curve specs on powered diagonal"));
        test.assertTrue(sawPowered,
            Text.literal("Straight segments should keep powered rail where legal"));

        Map<BlockPos, BlockArgumentParser.BlockResult> placed =
            writeRails(test, rails, new BlockPos(20, 1, 8));
        test.runAtTick(5, () -> {
            int vanilla = 0;
            int powered = 0;
            for (BlockPos pos : placed.keySet()) {
                var actual = test.getBlockState(pos);
                test.assertTrue(actual.canPlaceAt(test.getWorld(), test.getAbsolutePos(pos)),
                    Text.literal("Unsupported at " + pos + ": " + actual));
                if (actual.isOf(Blocks.RAIL)) {
                    vanilla++;
                } else if (actual.isOf(Blocks.POWERED_RAIL)) {
                    powered++;
                } else {
                    test.assertTrue(false, Text.literal("Unexpected " + actual));
                }
            }
            test.assertTrue(vanilla > 0, Text.literal("World must contain vanilla curve fallback"));
            test.assertTrue(powered + vanilla >= 4, Text.literal("Too few rails survived"));
            test.complete();
        });
    }

    private static RoadGenerationResult stairDiagonal(String material) {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos[] cols = {
            new BlockPos(0, 65, 0),
            new BlockPos(1, 65, 0),
            new BlockPos(1, 65, 1),
            new BlockPos(2, 65, 1),
            new BlockPos(2, 65, 2),
            new BlockPos(3, 65, 2),
            new BlockPos(3, 65, 3)
        };
        for (BlockPos rail : cols) {
            BlockPos bed = rail.down();
            result.placementRecords.put(bed, new BlockRecord(bed, "minecraft:air", "minecraft:stone"));
            result.placementRecords.put(rail, new BlockRecord(rail, "minecraft:air", material));
        }
        return result;
    }

    private static Map<BlockPos, String> railSpecs(RoadGenerationResult result) {
        Map<BlockPos, String> rails = new LinkedHashMap<>();
        for (Map.Entry<BlockPos, BlockRecord> entry : result.placementRecords.entrySet()) {
            BlockRecord record = entry.getValue();
            if (record != null && RoadRailShapeResolver.isRailBlockId(record.newBlockId)) {
                rails.put(entry.getKey().toImmutable(), record.newBlockId);
            }
        }
        return rails;
    }

    private static Map<BlockPos, BlockArgumentParser.BlockResult> writeRails(
            TestContext test,
            Map<BlockPos, String> rails,
            BlockPos origin) throws CommandSyntaxException {
        var registry = test.getWorld().getRegistryManager().getOrThrow(RegistryKeys.BLOCK);
        int minX = rails.keySet().stream().mapToInt(BlockPos::getX).min().orElse(0);
        int minY = rails.keySet().stream().mapToInt(BlockPos::getY).min().orElse(0);
        int minZ = rails.keySet().stream().mapToInt(BlockPos::getZ).min().orElse(0);
        Map<BlockPos, BlockArgumentParser.BlockResult> placed = new LinkedHashMap<>();
        for (Map.Entry<BlockPos, String> entry : rails.entrySet()) {
            BlockPos src = entry.getKey();
            BlockPos local = new BlockPos(
                origin.getX() + (src.getX() - minX),
                origin.getY() + (src.getY() - minY),
                origin.getZ() + (src.getZ() - minZ));
            test.setBlockState(local.down(), Blocks.STONE);
            var parsed = BlockArgumentParser.block(registry, entry.getValue(), false);
            test.assertTrue(
                test.getWorld().setBlockState(
                    test.getAbsolutePos(local), parsed.blockState(), Block.NOTIFY_ALL),
                Text.literal("Failed to place " + entry.getValue()));
            placed.put(local, parsed);
        }
        return placed;
    }
}
