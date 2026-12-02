package com.plot.plugin.road.pipeline.marking;

import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.solid.RoadGenerationResult;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class RoadRailPlacementPassTest {

    @Test
    void generatedParallelRunEndpointsNeverTurnIntoTheOtherTrack() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        for (int z : new int[]{0, 1}) {
            java.util.List<BlockPos> run = new java.util.ArrayList<>();
            for (int x = 0; x < 8; x++) {
                BlockPos pos = new BlockPos(x, 64, z);
                run.add(pos);
                result.recordPlacementOverride(pos, "minecraft:air", "minecraft:rail");
                result.recordPlacementOverride(pos.down(), "minecraft:air", "minecraft:stone");
            }
            result.expectedRailRuns.add(run);
        }
        RoadRailPlacementPass.apply(result);
        for (var run : result.expectedRailRuns) {
            for (BlockPos pos : run) {
                assertTrue(result.placementRecords.get(pos).newBlockId.contains("shape=east_west"));
            }
        }
        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(2, report.componentCount());
        assertEquals(0, report.expectedRunBreaks());
        assertFalse(report.hasIssues());
    }

    @Test
    void designedCornerRampAndClosedRunGenerateBeforeValidation() {
        for (java.util.List<BlockPos> run : java.util.List.of(
                java.util.List.of(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0),
                    new BlockPos(1, 64, 1), new BlockPos(1, 64, 2)),
                java.util.List.of(new BlockPos(0, 64, 0), new BlockPos(1, 65, 0), new BlockPos(2, 65, 0)),
                java.util.List.of(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0),
                    new BlockPos(1, 64, 1), new BlockPos(0, 64, 1), new BlockPos(0, 64, 0)))) {
            var result = new RoadGenerationResult(0);
            result.expectedRailRuns.add(run);
            for (BlockPos pos : run) {
                result.recordPlacementOverride(pos, "minecraft:air", "minecraft:rail");
                result.recordPlacementOverride(pos.down(), "minecraft:air", "minecraft:stone");
            }
            RoadRailPlacementPass.apply(result);
            assertFalse(RoadRailConnectivityValidator.validate(result).hasIssues());
        }
    }

    @Test
    void applyRewritesStraightRunWithEastWestShape() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        result.placementRecords.put(
            new BlockPos(0, 64, 0),
            new BlockRecord(new BlockPos(0, 64, 0), "minecraft:air", "minecraft:rail"));
        result.placementRecords.put(
            new BlockPos(1, 64, 0),
            new BlockRecord(new BlockPos(1, 64, 0), "minecraft:air", "minecraft:rail"));
        result.placementRecords.put(
            new BlockPos(2, 64, 0),
            new BlockRecord(new BlockPos(2, 64, 0), "minecraft:air", "minecraft:rail"));

        RoadRailPlacementPass.apply(result);

        assertTrue(result.placementRecords.get(new BlockPos(1, 64, 0)).newBlockId.contains("east_west"));
        assertTrue(result.placementRecords.get(new BlockPos(0, 64, 0)).newBlockId.contains("east_west"));
    }

    @Test
    void applyRewritesAscendingWhenNeighborIsHigher() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        result.placementRecords.put(
            new BlockPos(0, 64, 0),
            new BlockRecord(new BlockPos(0, 64, 0), "minecraft:air", "minecraft:rail"));
        result.placementRecords.put(
            new BlockPos(1, 65, 0),
            new BlockRecord(new BlockPos(1, 65, 0), "minecraft:air", "minecraft:rail"));

        RoadRailPlacementPass.apply(result);

        String low = result.placementRecords.get(new BlockPos(0, 64, 0)).newBlockId;
        assertTrue(low.contains("ascending_east"), "got " + low);
    }

    @Test
    void applyPreservesPoweredPropertyWhenRewritingShape() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        result.placementRecords.put(
            new BlockPos(0, 64, 0),
            new BlockRecord(
                new BlockPos(0, 64, 0),
                "minecraft:air",
                "minecraft:powered_rail[powered=true,shape=north_south]"));
        result.placementRecords.put(
            new BlockPos(1, 64, 0),
            new BlockRecord(
                new BlockPos(1, 64, 0),
                "minecraft:air",
                "minecraft:powered_rail[powered=true]"));

        RoadRailPlacementPass.apply(result);

        String left = result.placementRecords.get(new BlockPos(0, 64, 0)).newBlockId;
        assertTrue(left.contains("powered=true"), "got " + left);
        assertTrue(left.contains("east_west"), "got " + left);
    }

    @Test
    void teeJunctionKeepsThroughAxisDespiteSideNeighbor() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        // 南北贯通 + 东支：中心应南北
        result.placementRecords.put(
            new BlockPos(0, 64, -1), new BlockRecord(new BlockPos(0, 64, -1), "minecraft:air", "minecraft:rail"));
        result.placementRecords.put(
            new BlockPos(0, 64, 0), new BlockRecord(new BlockPos(0, 64, 0), "minecraft:air", "minecraft:rail"));
        result.placementRecords.put(
            new BlockPos(0, 64, 1), new BlockRecord(new BlockPos(0, 64, 1), "minecraft:air", "minecraft:rail"));
        result.placementRecords.put(
            new BlockPos(1, 64, 0), new BlockRecord(new BlockPos(1, 64, 0), "minecraft:air", "minecraft:rail"));

        RoadRailPlacementPass.apply(result);

        String center = result.placementRecords.get(new BlockPos(0, 64, 0)).newBlockId;
        assertTrue(center.contains("north_south"), "got " + center);
    }

    @Test
    void nonRailPlacementsUntouched() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        BlockPos pos = new BlockPos(0, 64, 0);
        result.placementRecords.put(pos, new BlockRecord(pos, "minecraft:air", "minecraft:stone"));
        RoadRailPlacementPass.apply(result);
        assertEquals("minecraft:stone", result.placementRecords.get(pos).newBlockId);
    }
}
