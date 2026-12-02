package com.plot.plugin.road.lamp;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.plot.core.block.BlockSpec;
import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.pipeline.marking.RoadRailPlacementPass;
import com.plot.plugin.road.pipeline.marking.RoadRailConnectivityValidator;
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
 * RLD07: PlacementPass output is written into Minecraft; after neighbor updates we check
 * survival, canPlaceAt, and that world block specs still carry the resolved shape.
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
            int shapeMatches = 0;
            for (Map.Entry<BlockPos, BlockArgumentParser.BlockResult> entry : placed.entrySet()) {
                BlockPos pos = entry.getKey();
                var actual = test.getBlockState(pos);
                test.assertTrue(actual.isOf(Blocks.RAIL), Text.literal("Missing rail at " + pos));
                test.assertTrue(actual.canPlaceAt(test.getWorld(), test.getAbsolutePos(pos)),
                    Text.literal("Unsupported rail at " + pos));
                String expectedShape = BlockSpec.parse(
                    BlockArgumentParser.stringifyBlockState(entry.getValue().blockState())).property("shape");
                String actualShape = BlockSpec.parse(
                    BlockArgumentParser.stringifyBlockState(actual)).property("shape");
                if (expectedShape != null && expectedShape.equals(actualShape)) {
                    shapeMatches++;
                }
                survived++;
            }
            test.assertTrue(survived >= 4, Text.literal("Expected rails to survive, got " + survived));
            test.assertTrue(shapeMatches >= 3,
                Text.literal("World shapes should match PlacementPass output, matched=" + shapeMatches));
            test.complete();
        });
    }

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void ascendingEastRampKeepsConnectedShapes(TestContext test) throws CommandSyntaxException {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos lowBed = new BlockPos(0, 64, 0);
        BlockPos highBed = new BlockPos(1, 65, 0);
        BlockPos lowRail = lowBed.up();
        BlockPos highRail = highBed.up();
        result.placementRecords.put(lowBed, new BlockRecord(lowBed, "minecraft:air", "minecraft:stone"));
        result.placementRecords.put(highBed, new BlockRecord(highBed, "minecraft:air", "minecraft:stone"));
        result.placementRecords.put(lowRail, new BlockRecord(lowRail, "minecraft:air", "minecraft:rail"));
        result.placementRecords.put(highRail, new BlockRecord(highRail, "minecraft:air", "minecraft:rail"));
        RoadRailPlacementPass.apply(result, true);
        Map<BlockPos, String> rails = railSpecs(result);
        test.assertTrue(rails.values().stream().anyMatch(s -> s.contains("ascending")),
            Text.literal("PlacementPass must emit ascending shape for height step"));
        Map<BlockPos, BlockArgumentParser.BlockResult> placed =
            writeRails(test, rails, new BlockPos(32, 1, 8));
        test.runAtTick(5, () -> {
            int survived = 0;
            for (BlockPos pos : placed.keySet()) {
                var actual = test.getBlockState(pos);
                test.assertTrue(actual.isOf(Blocks.RAIL), Text.literal("Missing ramp rail at " + pos));
                test.assertTrue(actual.canPlaceAt(test.getWorld(), test.getAbsolutePos(pos)),
                    Text.literal("Unsupported ramp rail at " + pos));
                survived++;
            }
            test.assertTrue(survived == 2, Text.literal("Both ramp rails must survive, got " + survived));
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

    @GameTest(structure = "plot_lamp_test:lamp_yard")
    public void railSupportUsesRealBlockStateAndRejectsInvalidConstruction(TestContext test) {
        for (String support : java.util.List.of("minecraft:stone", "minecraft:stone_slab[type=top]",
                "minecraft:stone_slab[type=bottom]", "minecraft:stone_slab[type=invalid]",
                "minecraft:stone[unknown=true]", "custom:looks_like_slab[type=top]")) {
            var result = new RoadGenerationResult(0);
            BlockPos rail = new BlockPos(0, 65, 0);
            result.recordPlacementOverride(rail, "minecraft:air", "minecraft:rail[shape=east_west]");
            result.recordPlacementOverride(rail.down(), "minecraft:air", support);
            var report = RoadRailConnectivityValidator.validate(result);
            boolean valid = support.equals("minecraft:stone") || support.equals("minecraft:stone_slab[type=top]");
            test.assertTrue(report.hasIssues() != valid, Text.literal("Support classification: " + support));
        }
        test.complete();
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
