package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.pipeline.marking.RoadRailConnectivityValidator;
import com.plot.plugin.road.pipeline.marking.RoadRailPlacementPass;
import com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver;
import com.plot.plugin.road.pipeline.marking.RoadRailWorldPath;
import com.plot.plugin.road.solid.RoadGenerationResult;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** RLC08 counterexamples for Phase 2.5.3.6-D. */
class RoadRailPhaseDTest {

    @Test
    void orthogonalBridgeOrderIsPreviousMidsCurrent() {
        List<BlockPos> bridge = RoadRailWorldPath.orthogonalColumns(
            new BlockPos(0, 65, 0), new BlockPos(1, 65, 1));
        assertEquals(3, bridge.size(), "A→B diagonal must insert exactly one mid");
        assertEquals(0, bridge.get(0).getX());
        assertEquals(0, bridge.get(0).getZ());
        assertEquals(1, bridge.get(2).getX());
        assertEquals(1, bridge.get(2).getZ());
        BlockPos mid = bridge.get(1);
        assertEquals(1, Math.abs(mid.getX() - bridge.get(0).getX()) + Math.abs(mid.getZ() - bridge.get(0).getZ()));
        assertEquals(1, Math.abs(mid.getX() - bridge.get(2).getX()) + Math.abs(mid.getZ() - bridge.get(2).getZ()));
    }

    @Test
    void diagonalExpectedRunIsFaceAdjacentInOrder() {
        RoadSystemConfig config = railConfig("rail-order");
        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadGenerationResult result = generator.generateFromPathPoints(
            List.of(new Vec2d(0, 0), new Vec2d(8, 8)),
            new FlatTerrainSampler(64));
        assertFalse(result.expectedRailRuns.isEmpty());
        List<BlockPos> run = result.expectedRailRuns.getFirst();
        assertTrue(run.size() >= 4);
        for (int i = 1; i < run.size(); i++) {
            BlockPos a = run.get(i - 1);
            BlockPos b = run.get(i);
            int manhattan = Math.abs(a.getX() - b.getX()) + Math.abs(a.getZ() - b.getZ());
            assertEquals(1, manhattan, "expected ordered A→C→B face steps at " + a + "→" + b);
        }
    }

    @Test
    void railNoneRailProducesTwoExpectedRuns() {
        RoadSystemConfig config = railConfig("rail-gap");
        config.setPathSampleDistance(5.0);
        RoadNetwork network = new RoadNetwork();
        var start = network.createNode(new Vec2d(0, 0));
        var end = network.createNode(new Vec2d(60, 0));
        var road = network.createRoad("rail-split");
        road.setWidth(5);
        road.setDesignEntryNodeId(start.getId());
        RoadCrossSection railStart = railSection();
        RoadCrossSection none = baseSection();
        none.getMarkings().setCenterLineStyle(CenterLineStyle.NONE);
        RoadCrossSection railAgain = railSection();
        road.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(0, railStart),
            StationCrossSection.at(20, none),
            StationCrossSection.at(40, railAgain)
        ), VariableCrossSectionTransitionMode.STEP));
        RoadEdge edge = network.createEdge(
            start.getId(), end.getId(),
            List.of(start.getPosition(), end.getPosition()), road.getId());

        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadGenerationResult result = generator.generateEdge(
            network, edge,
            network.getNode(edge.getStartNodeId()),
            network.getNode(edge.getEndNodeId()),
            new FlatTerrainSampler(64),
            null);

        assertEquals(2, result.expectedRailRuns.size(),
            "RAIL-NONE-RAIL must record two independent expected runs, got "
                + result.expectedRailRuns.size());
        RoadRailConnectivityValidator.Report report = RoadRailConnectivityValidator.validate(result);
        assertEquals(0, report.expectedRunBreaks(),
            "user-closed gap must not count as an unexpected run break");
    }

    @Test
    void expectedRunWithNoRailsReportsBreak() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        result.expectedRailRuns.add(List.of(
            new BlockPos(0, 65, 0),
            new BlockPos(1, 65, 0),
            new BlockPos(2, 65, 0)));
        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(1, report.expectedRunBreaks());
        assertTrue(report.hasIssues());
    }

    @Test
    void closedLoopWithBreakIsNotAutoPass() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        // Only three sides of a 2×2 loop — missing the closing cell.
        place(result, 0, 64, 0, "minecraft:oak_planks");
        place(result, 1, 64, 0, "minecraft:oak_planks");
        place(result, 1, 64, 1, "minecraft:oak_planks");
        place(result, 0, 65, 0, "minecraft:rail");
        place(result, 1, 65, 0, "minecraft:rail");
        place(result, 1, 65, 1, "minecraft:rail");
        result.expectedRailRuns.add(List.of(
            new BlockPos(0, 65, 0),
            new BlockPos(1, 65, 0),
            new BlockPos(1, 65, 1),
            new BlockPos(0, 65, 1),
            new BlockPos(0, 65, 0)));
        RoadRailPlacementPass.apply(result);
        var report = RoadRailConnectivityValidator.validate(result);
        assertTrue(report.expectedRunBreaks() >= 1,
            "open loop expected run must not pass just because start equals end");
    }

    @Test
    void fortyPercentTerminalMissingFailsExpectedRun() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        // Design 10 cells; only first 6 exist (40% missing) — RLD01 must fail.
        java.util.List<BlockPos> expected = new java.util.ArrayList<>();
        for (int x = 0; x < 10; x++) {
            expected.add(new BlockPos(x, 65, 0));
            if (x < 6) {
                place(result, x, 64, 0, "minecraft:oak_planks");
                place(result, x, 65, 0, "minecraft:rail");
            }
        }
        result.expectedRailRuns.add(expected);
        RoadRailPlacementPass.apply(result);
        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(1, report.expectedRunBreaks(),
            "40% terminal missing must fail even when surviving rails are connected");
        assertTrue(report.hasIssues());
    }

    @Test
    void closedLoopGapFarFromStartFails() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        // Ring around (1,1) missing only east cell (2,1); start at (0,1) still has two neighbors.
        int[][] placed = {
            {0, 0}, {1, 0}, {2, 0}, /* gap (2,1) */ {2, 2}, {1, 2}, {0, 2}, {0, 1}
        };
        for (int[] c : placed) {
            place(result, c[0], 64, c[1], "minecraft:oak_planks");
            place(result, c[0], 65, c[1], "minecraft:rail");
        }
        result.expectedRailRuns.add(List.of(
            new BlockPos(0, 65, 1),
            new BlockPos(0, 65, 0),
            new BlockPos(1, 65, 0),
            new BlockPos(2, 65, 0),
            new BlockPos(2, 65, 1),
            new BlockPos(2, 65, 2),
            new BlockPos(1, 65, 2),
            new BlockPos(0, 65, 2),
            new BlockPos(0, 65, 1)));
        RoadRailPlacementPass.apply(result);
        var report = RoadRailConnectivityValidator.validate(result);
        assertTrue(report.expectedRunBreaks() >= 1,
            "loop gap far from start must fail despite start degree ≥ 2");
    }

    @Test
    void forwardReverseCompareFullBlockPos() {
        RoadSystemConfig config = railConfig("rail-rev-full");
        RoadGenerator generator = new RoadGenerator(
            config,
            com.plot.test.world.IdentityCoordinateService.INSTANCE,
            com.plot.infrastructure.event.block.BlockProjectionHandler.getInstance());
        RoadGenerationResult forward = generator.generateFromPathPoints(
            List.of(new Vec2d(0, 0), new Vec2d(10, 10)), new FlatTerrainSampler(64));
        RoadGenerationResult reverse = generator.generateFromPathPoints(
            List.of(new Vec2d(10, 10), new Vec2d(0, 0)), new FlatTerrainSampler(64));
        assertEquals(railMap(forward), railMap(reverse));
    }

    private static Map<BlockPos, String> railMap(RoadGenerationResult result) {
        Map<BlockPos, String> map = new HashMap<>();
        for (var entry : result.placementRecords.entrySet()) {
            BlockRecord record = entry.getValue();
            if (record != null && RoadRailShapeResolver.isRailBlockId(record.newBlockId)) {
                map.put(entry.getKey().toImmutable(), record.newBlockId);
            }
        }
        return map;
    }

    private static void place(RoadGenerationResult result, int x, int y, int z, String id) {
        BlockPos pos = new BlockPos(x, y, z);
        result.placementRecords.put(pos, new BlockRecord(pos, "minecraft:air", id));
    }

    private static RoadSystemConfig railConfig(String name) {
        RoadSystemConfig config = new RoadSystemConfig(name);
        config.setRoadWidth(5);
        config.setIncludeShoulder(false);
        config.setIncludeSidewalk(false);
        config.setCenterLineStyle(CenterLineStyle.RAIL);
        return config;
    }

    private static RoadCrossSection baseSection() {
        RoadCrossSection section = new RoadCrossSection();
        section.getMarkings().setLaneDividers(false);
        section.getCarriageway().syncLaneCount(1);
        section.getCarriageway().setLaneWidthAt(0, 5);
        section.getCarriageway().syncDerivedWidth(CenterLineStyle.NONE, false, 0);
        return section;
    }

    private static RoadCrossSection railSection() {
        RoadCrossSection section = baseSection();
        section.getMarkings().setCenterLineStyle(CenterLineStyle.RAIL);
        section.getCarriageway().syncDerivedWidth(CenterLineStyle.RAIL, false, 0);
        return section;
    }
}
