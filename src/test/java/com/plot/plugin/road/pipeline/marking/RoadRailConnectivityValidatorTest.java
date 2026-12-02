package com.plot.plugin.road.pipeline.marking;

import com.plot.core.command.BlockRecord;
import com.plot.plugin.road.solid.RoadGenerationResult;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadRailConnectivityValidatorTest {

    @Test
    void unresolvedConstructionSupportBlocksButUnknownTerrainRemainsAdvisory() {
        BlockPos rail = new BlockPos(0, 65, 0);
        var result = new com.plot.plugin.road.solid.RoadGenerationResult(0);
        result.recordPlacementOverride(rail, "minecraft:air", "minecraft:rail[shape=east_west]");
        assertFalse(RoadRailConnectivityValidator.validate(result).hasIssues());
        result.recordPlacementOverride(rail.down(), "minecraft:air", "custom:looks_like_slab[type=top]");
        assertTrue(RoadRailConnectivityValidator.validate(result).hasIssues());
        assertEquals(RoadRailConnectivityValidator.SupportKind.UNKNOWN,
            RoadRailConnectivityValidator.classifySupport("minecraft:made_up_support", new java.util.HashMap<>()));
        assertTrue(RoadRailConnectivityValidator.classifySupport(
            "minecraft:stone_slab[type=nonsense]", new java.util.HashMap<>())
            != RoadRailConnectivityValidator.SupportKind.SOLID);
    }

    @Test
    void connectedRunWithSupportsHasNoIssues() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        place(result, 0, 64, 0, "minecraft:oak_planks");
        place(result, 1, 64, 0, "minecraft:oak_planks");
        place(result, 2, 64, 0, "minecraft:oak_planks");
        place(result, 0, 65, 0, "minecraft:rail");
        place(result, 1, 65, 0, "minecraft:rail");
        place(result, 2, 65, 0, "minecraft:rail");
        RoadRailPlacementPass.apply(result);

        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(3, report.railCount());
        assertEquals(0, report.orphanRails());
        assertEquals(0, report.shapeDiscontinuities());
        assertEquals(0, report.unsupportedRails());
        assertEquals(0, report.supportUnknownRails());
        assertFalse(report.hasIssues());
    }

    @Test
    void isolatedRailAmongOthersCountsAsOrphan() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        place(result, 0, 64, 0, "minecraft:oak_planks");
        place(result, 5, 64, 0, "minecraft:oak_planks");
        place(result, 0, 65, 0, "minecraft:rail");
        place(result, 5, 65, 0, "minecraft:rail");
        RoadRailPlacementPass.apply(result);

        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(2, report.orphanRails());
        assertTrue(report.hasIssues());
    }

    @Test
    void adjacentButWrongShapeCountsDiscontinuity() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        place(result, 0, 64, 0, "minecraft:oak_planks");
        place(result, 1, 64, 0, "minecraft:oak_planks");
        // 强制南北 shape 却东西相邻 → 轨向不连续
        place(result, 0, 65, 0, "minecraft:rail[shape=north_south]");
        place(result, 1, 65, 0, "minecraft:rail[shape=north_south]");

        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(0, report.orphanRails());
        assertTrue(report.shapeDiscontinuities() >= 1, "got " + report.shapeDiscontinuities());
        assertTrue(report.hasIssues());
    }

    @Test
    void missingSupportInRecordsWithAirIsConfirmed() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        place(result, 0, 64, 0, "minecraft:air");
        place(result, 1, 64, 0, "minecraft:air");
        place(result, 0, 65, 0, "minecraft:rail");
        place(result, 1, 65, 0, "minecraft:rail");
        RoadRailPlacementPass.apply(result);

        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(2, report.unsupportedRails());
        assertEquals(0, report.supportUnknownRails());
        assertTrue(report.hasIssues());
    }

    @Test
    void missingSupportCellNotInRecordsIsUnknown() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        place(result, 0, 65, 0, "minecraft:rail");
        place(result, 1, 65, 0, "minecraft:rail");
        RoadRailPlacementPass.apply(result);

        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(0, report.unsupportedRails());
        assertEquals(2, report.supportUnknownRails());
        // 支撑未知不单独构成 hasIssues（需读世界才能确认）
        assertFalse(report.hasIssues());
    }

    @Test
    void waterAndRailBelowAreNotValidSupport() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        place(result, 0, 64, 0, "minecraft:water");
        place(result, 1, 64, 0, "minecraft:rail");
        place(result, 0, 65, 0, "minecraft:rail");
        place(result, 1, 65, 0, "minecraft:rail");
        RoadRailPlacementPass.apply(result);

        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(2, report.unsupportedRails());
        assertTrue(report.hasIssues());
    }

    @Test
    void twoSegmentsWithOneCellGapCountShortGapAndComponents() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        for (int x = 0; x <= 2; x++) {
            place(result, x, 64, 0, "minecraft:oak_planks");
            place(result, x, 65, 0, "minecraft:rail");
        }
        for (int x = 4; x <= 6; x++) {
            place(result, x, 64, 0, "minecraft:oak_planks");
            place(result, x, 65, 0, "minecraft:rail");
        }
        RoadRailPlacementPass.apply(result);

        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(0, report.orphanRails());
        assertEquals(2, report.componentCount());
        assertTrue(report.shortGaps() >= 1, "gap at x=3 should be detected, gaps=" + report.shortGaps());
        assertTrue(report.hasGeometricGapAdvisory());
        assertFalse(report.hasIssues(), "geometric short gap alone must not block as design break");
    }

    @Test
    void flatRailsAcrossHeightDoNotCountAsConnected() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        place(result, 0, 64, 0, "minecraft:oak_planks");
        place(result, 1, 65, 0, "minecraft:oak_planks");
        place(result, 0, 65, 0, "minecraft:rail[shape=east_west]");
        place(result, 1, 66, 0, "minecraft:rail[shape=east_west]");

        var report = RoadRailConnectivityValidator.validate(result);
        assertTrue(report.shapeDiscontinuities() >= 1 || report.componentCount() >= 2,
            "flat rails at different heights must not pass slope connection");
    }

    @Test
    void grassBlockAndSnowBlockRemainValidSupport() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        place(result, 0, 64, 0, "minecraft:grass_block");
        place(result, 1, 64, 0, "minecraft:snow_block");
        place(result, 0, 65, 0, "minecraft:rail");
        place(result, 1, 65, 0, "minecraft:rail");
        RoadRailPlacementPass.apply(result);

        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(0, report.unsupportedRails());
        assertFalse(RoadRailConnectivityValidator.isNonSupportMaterial("minecraft:grass_block"));
        assertFalse(RoadRailConnectivityValidator.isNonSupportMaterial("minecraft:snow_block"));
        assertTrue(RoadRailConnectivityValidator.isNonSupportMaterial("minecraft:short_grass"));
        assertTrue(RoadRailConnectivityValidator.isNonSupportMaterial("minecraft:ladder"));
    }

    @Test
    void threeCellFacingGapCountsAsRunBreakNotIndependentLines() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        for (int x = 0; x <= 2; x++) {
            place(result, x, 64, 0, "minecraft:oak_planks");
            place(result, x, 65, 0, "minecraft:rail");
        }
        for (int x = 6; x <= 8; x++) {
            place(result, x, 64, 0, "minecraft:oak_planks");
            place(result, x, 65, 0, "minecraft:rail");
        }
        RoadRailPlacementPass.apply(result);

        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(0, report.shortGaps());
        assertTrue(report.runBreaks() >= 1, "3-cell gap should be a run break, breaks=" + report.runBreaks());
        assertTrue(report.hasGeometricGapAdvisory());
        assertFalse(report.hasIssues(), "geometric run break alone must not block as design break");
    }

    @Test
    void distantIndependentLinesDoNotCountAsRunBreak() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        for (int x = 0; x <= 2; x++) {
            place(result, x, 64, 0, "minecraft:oak_planks");
            place(result, x, 65, 0, "minecraft:rail");
        }
        for (int x = 20; x <= 22; x++) {
            place(result, x, 64, 0, "minecraft:oak_planks");
            place(result, x, 65, 0, "minecraft:rail");
        }
        RoadRailPlacementPass.apply(result);

        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(0, report.shortGaps());
        assertEquals(0, report.runBreaks());
        assertEquals(2, report.componentCount());
        assertFalse(report.hasIssues());
    }

    @Test
    void expectedRunBreaksWhenEndpointsAreDisconnected() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        for (int x = 0; x <= 2; x++) {
            place(result, x, 64, 0, "minecraft:oak_planks");
            place(result, x, 65, 0, "minecraft:rail");
        }
        for (int x = 10; x <= 12; x++) {
            place(result, x, 64, 0, "minecraft:oak_planks");
            place(result, x, 65, 0, "minecraft:rail");
        }
        result.expectedRailRuns.add(java.util.List.of(
            new BlockPos(0, 65, 0),
            new BlockPos(12, 65, 0)));
        RoadRailPlacementPass.apply(result);

        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(1, report.expectedRunBreaks());
        assertTrue(report.hasIssues());
    }

    @Test
    void expectedRunPassesWhenEndpointsShareConnectedComponent() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        for (int x = 0; x <= 4; x++) {
            place(result, x, 64, 0, "minecraft:oak_planks");
            place(result, x, 65, 0, "minecraft:rail");
        }
        result.expectedRailRuns.add(java.util.List.of(
            new BlockPos(0, 65, 0),
            new BlockPos(1, 65, 0),
            new BlockPos(2, 65, 0),
            new BlockPos(3, 65, 0),
            new BlockPos(4, 65, 0)));
        RoadRailPlacementPass.apply(result);

        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(0, report.expectedRunBreaks());
        assertFalse(report.hasIssues());
    }

    @Test
    void parallelDesignedRunsDoNotRequireLateralConnection() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        for (int x = 0; x <= 2; x++) {
            place(result, x, 64, 0, "minecraft:oak_planks");
            place(result, x, 64, 1, "minecraft:oak_planks");
            place(result, x, 65, 0, "minecraft:rail[shape=east_west]");
            place(result, x, 65, 1, "minecraft:rail[shape=east_west]");
        }
        result.expectedRailRuns.add(java.util.List.of(
            new BlockPos(0, 65, 0), new BlockPos(1, 65, 0), new BlockPos(2, 65, 0)));
        result.expectedRailRuns.add(java.util.List.of(
            new BlockPos(0, 65, 1), new BlockPos(1, 65, 1), new BlockPos(2, 65, 1)));

        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(0, report.shapeDiscontinuities(),
            "adjacent parallel tracks must not count as broken rails");
        assertEquals(0, report.expectedRunBreaks());
        assertFalse(report.hasIssues());
    }

    @Test
    void bottomSlabIsNotValidRailSupport() {
        assertEquals(
            RoadRailConnectivityValidator.SupportKind.NON_SUPPORT,
            RoadRailConnectivityValidator.classifySupport(
                "minecraft:stone_slab[type=bottom]", new java.util.HashMap<>()));
        assertEquals(
            RoadRailConnectivityValidator.SupportKind.SOLID,
            RoadRailConnectivityValidator.classifySupport(
                "minecraft:stone_slab[type=top]", new java.util.HashMap<>()));
    }

    private static void place(RoadGenerationResult result, int x, int y, int z, String blockId) {
        BlockPos pos = new BlockPos(x, y, z);
        result.placementRecords.put(pos, new BlockRecord(pos, "minecraft:air", blockId));
    }
}
