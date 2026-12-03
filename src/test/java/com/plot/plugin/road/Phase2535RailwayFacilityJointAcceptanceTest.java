package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.core.command.BlockRecord;
import com.plot.core.terrain.FlatTerrainSampler;
import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.RoadTopologyMode;
import com.plot.plugin.road.model.facility.RoadFacilityKind;
import com.plot.plugin.road.model.facility.RoadFacilitySide;
import com.plot.plugin.road.model.facility.RoadStationFacilities;
import com.plot.plugin.road.model.facility.StationFacilityRun;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.RoadCrossSection;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface;
import com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator;
import com.plot.plugin.road.pipeline.corridor.SurfaceOverlayAuthorization;
import com.plot.plugin.road.pipeline.marking.RoadMarkingGenerator;
import com.plot.plugin.road.pipeline.marking.RoadRailConnectivityValidator;
import com.plot.plugin.road.pipeline.marking.RoadRailPlacementPass;
import com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.plugin.road.terrain.RoadTerrainStyle;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.5.3.5 — Railway Facility Joint Acceptance (RFA01–RFA05).
 */
class Phase2535RailwayFacilityJointAcceptanceTest {

    // -------------------------------------------------------------------------
    // RFA01: Design rail run & elevation remap authority
    // -------------------------------------------------------------------------

    @Test
    void rfa01LegitimateOneBlockBedRemapPasses() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        List<BlockPos> run = new ArrayList<>();
        for (int x = 0; x <= 4; x++) {
            int designY = 65;
            // Column x == 2 legitimately remapped its pavement bed from 64 -> 65.
            int actualBedY = (x == 2) ? 65 : 64;
            int actualRailY = actualBedY + 1;
            BlockPos bedPos = new BlockPos(x, actualBedY, 0);
            result.recordExpectedRoadSurface(new ExpectedRoadSurface(
                bedPos, "minecraft:stone", RoadSolidLayer.ROAD, "edge-1"));
            place(result, x, actualBedY, 0, "minecraft:stone");
            place(result, x, actualRailY, 0, "minecraft:rail");
            run.add(new BlockPos(x, designY, 0));
        }
        result.expectedRailRuns.add(run);

        RoadRailPlacementPass.apply(result, true);
        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(0, report.expectedRunBreaks(), "Authorized 1-block bed remap must pass");
        assertEquals(0, report.shapeDiscontinuities());
        assertEquals(0, report.unsupportedRails());
        assertFalse(report.hasIssues());
    }

    @Test
    void rfa01EntireRailShiftedUpOneBlockFailsEvenWithSolidSupport() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        List<BlockPos> run = new ArrayList<>();
        for (int x = 0; x <= 4; x++) {
            // Expected carriageway is at y=64; design rail is at y=65.
            result.recordExpectedRoadSurface(new ExpectedRoadSurface(
                new BlockPos(x, 64, 0), "minecraft:stone", RoadSolidLayer.ROAD, "edge-1"));
            place(result, x, 64, 0, "minecraft:stone");
            // Erroneously placed solid block at y=65 and shifted entire rail to y=66 (no expected surface at 65).
            place(result, x, 65, 0, "minecraft:stone");
            place(result, x, 66, 0, "minecraft:rail");
            run.add(new BlockPos(x, 65, 0));
        }
        result.expectedRailRuns.add(run);

        RoadRailPlacementPass.apply(result, true);
        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(1, report.expectedRunBreaks(),
            "Entire rail shifted +1 without authorized bed remap must fail expected run validation");
        assertTrue(report.hasIssues());
    }

    @Test
    void rfa01FloatingRailShiftedUpOneBlockFailsWithoutExpectedSurfaces() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        List<BlockPos> run = new ArrayList<>();
        for (int x = 0; x <= 4; x++) {
            place(result, x, 64, 0, "minecraft:stone");
            place(result, x, 65, 0, "minecraft:air");
            place(result, x, 66, 0, "minecraft:rail");
            run.add(new BlockPos(x, 65, 0));
        }
        result.expectedRailRuns.add(run);

        RoadRailPlacementPass.apply(result, true);
        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(1, report.expectedRunBreaks(), "Floating rail shifted +1 must not pass via Y±1 tolerance");
        assertTrue(report.unsupportedRails() > 0);
        assertTrue(report.hasIssues());
    }

    @Test
    void rfa01StackedOrAdjacentRailwayDoesNotBorrowOtherRailVoxel() {
        RoadGenerationResult result = new RoadGenerationResult(0);
        List<BlockPos> lowerRun = new ArrayList<>();
        List<BlockPos> upperRun = new ArrayList<>();
        for (int x = 0; x <= 4; x++) {
            // Lower railway at y=65 (bed y=64), missing its rail at x==2.
            result.recordExpectedRoadSurface(new ExpectedRoadSurface(
                new BlockPos(x, 64, 0), "minecraft:stone", RoadSolidLayer.ROAD, "lower-edge"));
            place(result, x, 64, 0, "minecraft:stone");
            if (x != 2) {
                place(result, x, 65, 0, "minecraft:rail");
            }
            lowerRun.add(new BlockPos(x, 65, 0));

            // Upper railway at y=66 (bed y=65) overlapping at x==2 (or adjacent elevation).
            if (x == 2) {
                result.recordExpectedRoadSurface(new ExpectedRoadSurface(
                    new BlockPos(x, 65, 0), "minecraft:stone", RoadSolidLayer.ROAD, "upper-edge"));
                place(result, x, 65, 0, "minecraft:stone");
                place(result, x, 66, 0, "minecraft:rail");
            }
            upperRun.add(new BlockPos(x, 66, 0));
            if (x != 2) {
                result.recordExpectedRoadSurface(new ExpectedRoadSurface(
                    new BlockPos(x, 65, 0), "minecraft:stone", RoadSolidLayer.ROAD, "upper-edge"));
                place(result, x, 65, 0, "minecraft:stone");
                place(result, x, 66, 0, "minecraft:rail");
            }
        }
        result.expectedRailRuns.add(lowerRun);
        result.expectedRailRuns.add(upperRun);

        RoadRailPlacementPass.apply(result, true);
        var report = RoadRailConnectivityValidator.validate(result);
        assertEquals(1, report.expectedRunBreaks(),
            "Missing lower rail must NOT borrow upper railway's rail voxel at y+1");
        assertTrue(report.hasIssues());
    }

    // -------------------------------------------------------------------------
    // RFA02: Orthogonal bridge rail authorization
    // -------------------------------------------------------------------------

    @Test
    void rfa02DiagonalNarrowRoadBridgeRailsStayOnCarriagewayAndAvoidSidewalk() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("narrow-diag-rail");
        road.setWidth(3);
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(2);
        road.setCenterLineStyle(CenterLineStyle.RAIL);
        road.setMarkingMaterial("minecraft:rail");

        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(20, 20));
        a.setManualElevation(64.0, ManualElevationOrigin.USER);
        b.setManualElevation(64.0, ManualElevationOrigin.USER);
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());

        RoadSystemConfig config = baseConfig("rfa02-narrow-diag");
        config.setIncludeShoulder(true);
        RoadGenerationResult result = runNetwork(network, config, new FlatTerrainSampler(64));

        Map<BlockPos, String> rails = railMap(result);
        assertTrue(rails.size() >= 20, "Diagonal railway must generate rails, got " + rails.size());
        for (BlockPos railPos : rails.keySet()) {
            ExpectedRoadSurface bed = result.expectedRoadSurfaces.get(railPos.down());
            assertNotNull(bed, "Every rail (including orthogonal bridge cells) must sit on an expected surface at " + railPos);
            assertEquals(RoadSolidLayer.ROAD, bed.layer(),
                "Rail must sit on ROAD carriageway, not " + bed.layer() + " at " + railPos);
        }
        assertEquals(0, result.railOrphanCount);
        assertEquals(0, result.railShapeDiscontinuityCount);
        assertEquals(0, result.railUnsupportedCount);
        assertEquals(0, result.railExpectedRunBreakCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @ParameterizedTest
    @EnumSource(VariableCrossSectionTransitionMode.class)
    void rfa02AndRfa03VariableSectionRailsAndSleepersRespectLocalRailInterval(
            VariableCrossSectionTransitionMode mode) {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("vcs-diag-rail-" + mode);
        road.setWidth(3);
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(2);
        road.setCenterLineStyle(CenterLineStyle.RAIL);
        road.setMarkingMaterial("minecraft:rail");

        RoadCrossSection railSection = road.getCrossSection().copy();
        railSection.getMarkings().setCenterLineStyle(CenterLineStyle.RAIL);
        railSection.getMarkings().setMaterial("minecraft:rail");
        RoadCrossSection plainSection = road.getCrossSection().copy();
        plainSection.getMarkings().setCenterLineStyle(CenterLineStyle.NONE);
        plainSection.getMarkings().setLaneDividers(false);

        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(24, 24));
        a.setManualElevation(64.0, ManualElevationOrigin.USER);
        b.setManualElevation(64.0, ManualElevationOrigin.USER);
        road.setDesignEntryNodeId(a.getId());
        road.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(0.0, railSection),
            StationCrossSection.at(10.0, plainSection),
            StationCrossSection.at(20.0, railSection)), mode));
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());

        RoadSystemConfig config = baseConfig("rfa02-03-vcs-" + mode);
        RoadGenerationResult result = runNetwork(network, config, new FlatTerrainSampler(64));

        assertEquals(2, result.expectedRailRuns.size(), "RAIL-NONE-RAIL must produce 2 expected runs");
        Map<BlockPos, String> rails = railMap(result);
        Map<BlockPos, String> sleepers = sleeperMap(result);
        assertTrue(rails.size() >= 10, "Must place rails in both RAIL intervals");
        assertFalse(sleepers.isEmpty(), "Must place sleepers in RAIL intervals");

        // Verify no rail or sleeper intrudes into the middle NONE interval
        // (STEP switches at 10..20; SMOOTH switches discrete attributes at midpoints 5..15)
        // or onto SIDEWALK/SHOULDER.
        double noneMin = mode == VariableCrossSectionTransitionMode.STEP ? 11.5 : 6.5;
        double noneMax = mode == VariableCrossSectionTransitionMode.STEP ? 18.5 : 13.5;
        double invSqrt2 = 1.0 / Math.sqrt(2.0);
        for (BlockPos railPos : rails.keySet()) {
            ExpectedRoadSurface bed = result.expectedRoadSurfaces.get(railPos.down());
            assertNotNull(bed, "Rail must have expected bed at " + railPos);
            assertEquals(RoadSolidLayer.ROAD, bed.layer(), "Rail must stay on ROAD at " + railPos);
            double proj = (railPos.getX() + railPos.getZ()) * invSqrt2;
            assertFalse(proj > noneMin && proj < noneMax,
                "Rail/bridge cell must not intrude into NONE interval at " + railPos + " (proj=" + proj + ")");
        }
        for (BlockPos sleeperPos : sleepers.keySet()) {
            ExpectedRoadSurface host = result.expectedRoadSurfaces.get(sleeperPos);
            assertNotNull(host, "Sleeper must sit on expected surface at " + sleeperPos);
            assertEquals(RoadSolidLayer.ROAD, host.layer(),
                "Sleeper must stay on ROAD carriageway, not " + host.layer() + " at " + sleeperPos);
            SurfaceOverlayAuthorization auth = result.surfaceOverlayAuthorizations.get(sleeperPos);
            assertNotNull(auth, "Sleeper must carry SurfaceOverlayAuthorization at " + sleeperPos);
            assertEquals(RoadSolidLayer.ROAD, auth.expectedSurfaceLayer());
            double proj = (sleeperPos.getX() + sleeperPos.getZ()) * invSqrt2;
            assertFalse(proj > noneMin && proj < noneMax,
                "Sleeper voxel must not spill into NONE interval at " + sleeperPos + " (proj=" + proj + ")");
        }
        assertEquals(0, result.railExpectedRunBreakCount);
        assertEquals(0, result.railUnsupportedCount);
        assertEquals(0, result.railShapeDiscontinuityCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void rfa03ReverseEdgeStorageProducesIdenticalRailsAndSleepers() {
        RoadSystemConfig config = baseConfig("rfa03-reverse");
        // Straight integer-length edge: both rails and sleepers match voxel-for-voxel.
        RoadGenerationResult straightFwd = buildSingleEdgeRail(
            config, new Vec2d(0, 0), new Vec2d(20, 0), false);
        RoadGenerationResult straightRev = buildSingleEdgeRail(
            config, new Vec2d(0, 0), new Vec2d(20, 0), true);
        assertEquals(railMap(straightFwd), railMap(straightRev), "Straight forward/reverse rails must match");
        assertEquals(sleeperMap(straightFwd), sleeperMap(straightRev), "Straight forward/reverse sleepers must match");

        // 45-degree diagonal: rails match voxel-for-voxel; sleepers stay strictly on ROAD with matching count.
        RoadGenerationResult diagFwd = buildSingleEdgeRail(
            config, new Vec2d(0, 0), new Vec2d(16, 16), false);
        RoadGenerationResult diagRev = buildSingleEdgeRail(
            config, new Vec2d(0, 0), new Vec2d(16, 16), true);
        assertEquals(railMap(diagFwd), railMap(diagRev), "Diagonal forward/reverse rails must match");
        Map<BlockPos, String> fwdSleepers = sleeperMap(diagFwd);
        Map<BlockPos, String> revSleepers = sleeperMap(diagRev);
        assertFalse(fwdSleepers.isEmpty());
        assertTrue(Math.abs(fwdSleepers.size() - revSleepers.size()) <= 3,
            "Diagonal forward/reverse sleeper count should stay within rounding tolerance: "
                + fwdSleepers.size() + " vs " + revSleepers.size());
        for (BlockPos pos : revSleepers.keySet()) {
            ExpectedRoadSurface host = diagRev.expectedRoadSurfaces.get(pos);
            assertNotNull(host);
            assertEquals(RoadSolidLayer.ROAD, host.layer(), "Reverse-edge sleeper must stay on ROAD at " + pos);
        }
    }

    // -------------------------------------------------------------------------
    // RFA05: Joint railway scenarios (geometry, junctions, structures, topology, facilities)
    // -------------------------------------------------------------------------

    @Test
    void rfa05StraightDiagonalSCurveAndSlopedRailwaysPassJointAcceptance() {
        RoadSystemConfig config = baseConfig("rfa05-geom");
        record Case(String name, List<Vec2d> pts, double startY, double endY) {
        }
        List<Case> cases = List.of(
            new Case("straight", List.of(new Vec2d(0, 0), new Vec2d(24, 0)), 64.0, 64.0),
            new Case("diagonal", List.of(new Vec2d(0, 0), new Vec2d(18, 18)), 64.0, 64.0),
            new Case("s-curve", List.of(new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(16, 8), new Vec2d(26, 8)), 64.0, 64.0),
            new Case("sloped-up", List.of(new Vec2d(0, 0), new Vec2d(24, 0)), 64.0, 68.0),
            new Case("sloped-down", List.of(new Vec2d(0, 0), new Vec2d(24, 0)), 68.0, 64.0));

        for (Case c : cases) {
            RoadNetwork network = new RoadNetwork();
            Road road = network.createRoad("geom-rail-" + c.name());
            road.setWidth(5);
            road.setIncludeSidewalk(false);
            road.setCenterLineStyle(CenterLineStyle.RAIL);
            road.setMarkingMaterial("minecraft:rail");
            RoadNode a = network.createNode(c.pts().getFirst());
            RoadNode b = network.createNode(c.pts().getLast());
            a.setManualElevation(c.startY(), ManualElevationOrigin.USER);
            b.setManualElevation(c.endY(), ManualElevationOrigin.USER);
            network.createEdge(a.getId(), b.getId(), c.pts(), road.getId());

            RoadGenerationResult result = runNetwork(network, config, new FlatTerrainSampler(64));
            assertTrue(result.railBlockCount >= 15, c.name() + " must generate rails");
            assertFalse(sleeperMap(result).isEmpty(), c.name() + " must generate sleepers");
            assertEquals(0, result.railOrphanCount, c.name());
            assertEquals(0, result.railShapeDiscontinuityCount, c.name());
            assertEquals(0, result.railUnsupportedCount, c.name());
            assertEquals(0, result.railExpectedRunBreakCount, c.name());
            assertEquals(1, result.railComponentCount, c.name());
            assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result), c.name());
        }
    }

    @Test
    void rfa05AtGradeTAndCrossAndSkewRailwayJunctionsPassJointAcceptance() {
        RoadSystemConfig config = baseConfig("rfa05-junctions");
        // 1) Cross junction
        RoadNetwork cross = new RoadNetwork();
        Road rEW = cross.createRoad("ew");
        rEW.setWidth(5);
        rEW.setCenterLineStyle(CenterLineStyle.RAIL);
        Road rNS = cross.createRoad("ns");
        rNS.setWidth(5);
        rNS.setCenterLineStyle(CenterLineStyle.RAIL);
        RoadNode c = cross.createNode(new Vec2d(0, 0));
        RoadNode w = cross.createNode(new Vec2d(-20, 0));
        RoadNode e = cross.createNode(new Vec2d(20, 0));
        RoadNode n = cross.createNode(new Vec2d(0, -20));
        RoadNode s = cross.createNode(new Vec2d(0, 20));
        for (RoadNode node : List.of(c, w, e, n, s)) {
            node.setManualElevation(64.0, ManualElevationOrigin.USER);
        }
        cross.createEdge(w.getId(), c.getId(), List.of(w.getPosition(), c.getPosition()), rEW.getId());
        cross.createEdge(c.getId(), e.getId(), List.of(c.getPosition(), e.getPosition()), rEW.getId());
        cross.createEdge(n.getId(), c.getId(), List.of(n.getPosition(), c.getPosition()), rNS.getId());
        cross.createEdge(c.getId(), s.getId(), List.of(c.getPosition(), s.getPosition()), rNS.getId());

        RoadGenerationResult crossRes = runNetwork(cross, config, new FlatTerrainSampler(64));
        assertTrue(crossRes.railBlockCount >= 75, "cross rails=" + crossRes.railBlockCount);
        assertNotNull(crossRes.placementRecords.get(new BlockPos(0, 65, 0)));
        assertTrue(RoadRailShapeResolver.isRailBlockId(
            crossRes.placementRecords.get(new BlockPos(0, 65, 0)).newBlockId),
            "Center crossing voxel (0,65,0) must carry a rail (through-track priority)");
        assertEquals(0, crossRes.railOrphanCount);
        assertEquals(0, crossRes.railUnsupportedCount);
        // Decorative 4-way crossing: one through-axis owns (0,65,0), perpendicular arms terminate cleanly at ±1.
        assertTrue(crossRes.railExpectedRunBreakCount <= 2,
            "At most the 2 perpendicular crossing arms may terminate at the single through-track center cell");
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(crossRes));

        // 2) T + 45-degree skew junction
        RoadNetwork skewT = new RoadNetwork();
        Road main = skewT.createRoad("main");
        main.setWidth(5);
        main.setCenterLineStyle(CenterLineStyle.RAIL);
        Road branch = skewT.createRoad("branch");
        branch.setWidth(5);
        branch.setCenterLineStyle(CenterLineStyle.RAIL);
        RoadNode tc = skewT.createNode(new Vec2d(0, 0));
        RoadNode tw = skewT.createNode(new Vec2d(-20, 0));
        RoadNode te = skewT.createNode(new Vec2d(20, 0));
        RoadNode tne = skewT.createNode(new Vec2d(16, 16));
        for (RoadNode node : List.of(tc, tw, te, tne)) {
            node.setManualElevation(64.0, ManualElevationOrigin.USER);
        }
        skewT.createEdge(tw.getId(), tc.getId(), List.of(tw.getPosition(), tc.getPosition()), main.getId());
        skewT.createEdge(tc.getId(), te.getId(), List.of(tc.getPosition(), te.getPosition()), main.getId());
        skewT.createEdge(tc.getId(), tne.getId(), List.of(tc.getPosition(), tne.getPosition()), branch.getId());

        RoadGenerationResult skewRes = runNetwork(skewT, config, new FlatTerrainSampler(64));
        assertTrue(skewRes.railBlockCount >= 55, "skew T rails=" + skewRes.railBlockCount);
        assertEquals(0, skewRes.railOrphanCount);
        assertEquals(0, skewRes.railUnsupportedCount);
        // Decorative 3-way skew T: main through-track is continuous; branch arm terminates at center cell.
        assertTrue(skewRes.railExpectedRunBreakCount <= 1,
            "At most the 1 branch arm may terminate at the through-track center cell");
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(skewRes));
    }

    @Test
    void rfa05BridgeTunnelAndGradeSeparatedRailwaysPassJointAcceptance() {
        RoadSystemConfig config = baseConfig("rfa05-structures");

        // 1) Bridge railway over valley
        TerrainSampler valley = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                return (point.x >= 12.0 && point.x <= 28.0) ? 54 : 64;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= ((x >= 12 && x <= 28) ? 54 : 64);
            }
        };
        RoadNetwork bridgeNet = singleRailwayNetwork("bridge-rail", new Vec2d(0, 0), new Vec2d(40, 0), 64, 64);
        RoadGenerationResult bridgeRes = runNetwork(bridgeNet, config, valley);
        assertTrue(bridgeRes.railBlockCount >= 35,
            "bridge railCount=" + bridgeRes.railBlockCount
                + " expRun0=" + bridgeRes.expectedRailRuns.getFirst().stream()
                    .filter(p -> p.getX() >= 27 && p.getX() <= 37).toList()
                + " expSurfs=" + bridgeRes.expectedRoadSurfaces.entrySet().stream()
                    .filter(e -> e.getKey().getX() >= 27 && e.getKey().getX() <= 37 && e.getKey().getZ() == 0)
                    .map(e -> e.getKey() + ":" + e.getValue().layer()).toList()
                + " railsAt27_37=" + railMap(bridgeRes).keySet().stream()
                    .filter(p -> p.getX() >= 27 && p.getX() <= 37).sorted().toList());
        assertFalse(bridgeRes.bridgeBlocks.isEmpty(), "Bridge railway must build bridge structure");
        assertEquals(0, bridgeRes.railExpectedRunBreakCount);
        assertEquals(0, bridgeRes.railUnsupportedCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(bridgeRes));

        // 2) Tunnel railway through mountain
        TerrainSampler mountain = new TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                return (point.x >= 12.0 && point.x <= 28.0) ? 78 : 64;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= ((x >= 12 && x <= 28) ? 78 : 64);
            }
        };
        RoadNetwork tunnelNet = singleRailwayNetwork("tunnel-rail", new Vec2d(0, 0), new Vec2d(40, 0), 64, 64);
        RoadGenerationResult tunnelRes = runNetwork(tunnelNet, config, mountain);
        assertTrue(tunnelRes.railBlockCount >= 35);
        assertFalse(tunnelRes.expectedTunnelLining.isEmpty(), "Tunnel railway must build tunnel lining");
        assertEquals(0, tunnelRes.railExpectedRunBreakCount);
        assertEquals(0, tunnelRes.railUnsupportedCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(tunnelRes),
            "tunnel blocking: unclearedCavity=" + tunnelRes.unclearedTunnelCavityCount
                + " missingLining=" + tunnelRes.missingTunnelLiningCount
                + " acceptance=" + FinalPlacementAcceptanceValidator.validate(tunnelRes));

        // 3) Grade-separated upper/lower crossing railways
        RoadNetwork sepNet = new RoadNetwork();
        Road lower = sepNet.createRoad("lower-rail");
        lower.setWidth(5);
        lower.setCenterLineStyle(CenterLineStyle.RAIL);
        Road upper = sepNet.createRoad("upper-rail");
        upper.setWidth(5);
        upper.setCenterLineStyle(CenterLineStyle.RAIL);
        RoadNode center = sepNet.createNode(new Vec2d(0, 0));
        center.setManualElevation(64.0, ManualElevationOrigin.USER);
        center.setGradeSeparated(true);
        center.setElevatedRoadId(upper.getId());
        RoadNode w = sepNet.createNode(new Vec2d(-24, 0));
        RoadNode e = sepNet.createNode(new Vec2d(24, 0));
        RoadNode n = sepNet.createNode(new Vec2d(0, -24));
        RoadNode s = sepNet.createNode(new Vec2d(0, 24));
        w.setManualElevation(64.0, ManualElevationOrigin.USER);
        e.setManualElevation(64.0, ManualElevationOrigin.USER);
        n.setManualElevation(71.0, ManualElevationOrigin.USER);
        s.setManualElevation(71.0, ManualElevationOrigin.USER);
        sepNet.createEdge(w.getId(), center.getId(), List.of(w.getPosition(), center.getPosition()), lower.getId());
        sepNet.createEdge(center.getId(), e.getId(), List.of(center.getPosition(), e.getPosition()), lower.getId());
        sepNet.createEdge(n.getId(), center.getId(), List.of(n.getPosition(), center.getPosition()), upper.getId());
        sepNet.createEdge(center.getId(), s.getId(), List.of(center.getPosition(), s.getPosition()), upper.getId());

        RoadGenerationResult sepRes = runNetwork(sepNet, config, new FlatTerrainSampler(64));
        Map<BlockPos, String> sepRails = railMap(sepRes);
        boolean hasLower = sepRails.keySet().stream().anyMatch(p -> p.getY() <= 66);
        boolean hasUpper = sepRails.keySet().stream().anyMatch(p -> p.getY() >= 71);
        assertTrue(hasLower && hasUpper, "Grade-separated crossing must place both lower and upper rails");
        assertTrue(sepRes.railComponentCount >= 2, "Upper and lower railways must remain independent components");
        assertEquals(0, sepRes.railExpectedRunBreakCount);
        assertEquals(0, sepRes.railUnsupportedCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(sepRes));
    }

    @Test
    void rfa05OpenAndLoopTopologyRailwaysPassJointAcceptance() {
        RoadSystemConfig config = baseConfig("rfa05-loop");
        RoadNetwork loopNet = new RoadNetwork();
        Road loop = loopNet.createRoad("loop-rail");
        loop.setWidth(5);
        loop.setIncludeSidewalk(false);
        loop.setCenterLineStyle(CenterLineStyle.RAIL);
        loop.setTopologyMode(RoadTopologyMode.LOOP);

        RoadNode n0 = loopNet.createNode(new Vec2d(0, 0));
        RoadNode n1 = loopNet.createNode(new Vec2d(20, 0));
        RoadNode n2 = loopNet.createNode(new Vec2d(20, 20));
        RoadNode n3 = loopNet.createNode(new Vec2d(0, 20));
        for (RoadNode node : List.of(n0, n1, n2, n3)) {
            node.setManualElevation(64.0, ManualElevationOrigin.USER);
        }
        loopNet.createEdge(n0.getId(), n1.getId(), List.of(n0.getPosition(), n1.getPosition()), loop.getId());
        loopNet.createEdge(n1.getId(), n2.getId(), List.of(n1.getPosition(), n2.getPosition()), loop.getId());
        loopNet.createEdge(n2.getId(), n3.getId(), List.of(n2.getPosition(), n3.getPosition()), loop.getId());
        loopNet.createEdge(n3.getId(), n0.getId(), List.of(n3.getPosition(), n0.getPosition()), loop.getId());

        RoadGenerationResult loopRes = runNetwork(loopNet, config, new FlatTerrainSampler(64));
        assertTrue(loopRes.railBlockCount >= 60);
        assertEquals(1, loopRes.railComponentCount, "LOOP railway must form one closed connected component");
        assertEquals(0, loopRes.railExpectedRunBreakCount);
        assertEquals(0, loopRes.railOrphanCount);
        assertEquals(0, loopRes.railUnsupportedCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(loopRes));
    }

    @Test
    void rfa05IndependentRailwaysAreNotForciblyConnected() {
        RoadNetwork network = new RoadNetwork();
        Road r1 = network.createRoad("indep-1");
        r1.setWidth(5);
        r1.setCenterLineStyle(CenterLineStyle.RAIL);
        Road r2 = network.createRoad("indep-2");
        r2.setWidth(5);
        r2.setCenterLineStyle(CenterLineStyle.RAIL);

        RoadNode a1 = network.createNode(new Vec2d(0, 0));
        RoadNode b1 = network.createNode(new Vec2d(20, 0));
        RoadNode a2 = network.createNode(new Vec2d(0, 12));
        RoadNode b2 = network.createNode(new Vec2d(20, 12));
        for (RoadNode node : List.of(a1, b1, a2, b2)) {
            node.setManualElevation(64.0, ManualElevationOrigin.USER);
        }
        network.createEdge(a1.getId(), b1.getId(), List.of(a1.getPosition(), b1.getPosition()), r1.getId());
        network.createEdge(a2.getId(), b2.getId(), List.of(a2.getPosition(), b2.getPosition()), r2.getId());

        RoadGenerationResult result = runNetwork(network, baseConfig("rfa05-indep"), new FlatTerrainSampler(64));
        assertEquals(2, result.railComponentCount, "Independent railways must not be forcibly connected");
        assertEquals(0, result.railExpectedRunBreakCount);
        assertEquals(0, result.railOrphanCount);
        assertEquals(0, result.railUnsupportedCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void rfa05NonUnitCoordinateProjectionRailwayPasses() {
        RoadNetwork network = singleRailwayNetwork("scaled-rail", new Vec2d(0, 0), new Vec2d(30, 20), 64, 64);
        RoadSystemConfig config = baseConfig("rfa05-scaled");
        RoadGenerator generator = new RoadGenerator(
            config,
            SnapshotCoordinateService.uniformScale(2.0),
            BlockProjectionHandler.getInstance());
        RoadGenerationResult result = new RoadNetworkGenerator(generator)
            .generatePreview(network, new FlatTerrainSampler(64))
            .aggregate();

        assertTrue(result.railBlockCount >= 15);
        assertFalse(sleeperMap(result).isEmpty());
        assertEquals(0, result.railExpectedRunBreakCount);
        assertEquals(0, result.railOrphanCount);
        assertEquals(0, result.railUnsupportedCount);
        assertEquals(0, result.railShapeDiscontinuityCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void rfa05StationFacilitiesGuardrailsAndRetainingWallsCoexistWithRailway() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("rail-with-station-facilities");
        road.setWidth(5);
        road.setIncludeSidewalk(false);
        road.setCenterLineStyle(CenterLineStyle.RAIL);
        road.setMarkingMaterial("minecraft:rail");
        road.setStationFacilities(new RoadStationFacilities(List.of(
            new StationFacilityRun(4.0, 26.0, RoadFacilityKind.GUARDRAIL, RoadFacilitySide.BOTH,
                "minecraft:oak_fence", 1.0),
            new StationFacilityRun(6.0, 24.0, RoadFacilityKind.RETAINING_WALL, RoadFacilitySide.LEFT,
                "minecraft:cobblestone", 2.0))));

        RoadNode a = network.createNode(new Vec2d(0, 0));
        RoadNode b = network.createNode(new Vec2d(30, 0));
        a.setManualElevation(64.0, ManualElevationOrigin.USER);
        b.setManualElevation(64.0, ManualElevationOrigin.USER);
        network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());

        // Embankment terrain (y=61 under y=64 road) so retaining walls actually construct along the slope.
        RoadGenerationResult result = runNetwork(network, baseConfig("rfa05-facilities"), new FlatTerrainSampler(61));

        assertTrue(result.railBlockCount >= 25, "Railway must generate rails alongside station facilities");
        assertFalse(sleeperMap(result).isEmpty(), "Railway must generate sleepers alongside station facilities");
        long guardrails = result.placementRecords.values().stream()
            .filter(r -> r != null && "minecraft:oak_fence".equals(r.newBlockId))
            .count();
        long walls = result.placementRecords.values().stream()
            .filter(r -> r != null && "minecraft:cobblestone".equals(r.newBlockId))
            .count();
        assertTrue(guardrails > 0, "Guardrails must be placed along chainage interval");
        assertTrue(walls > 0, "Retaining walls must be placed along chainage interval");
        assertEquals(0, result.railExpectedRunBreakCount);
        assertEquals(0, result.railOrphanCount);
        assertEquals(0, result.railUnsupportedCount);
        assertEquals(0, result.railShapeDiscontinuityCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static RoadSystemConfig baseConfig(String id) {
        RoadSystemConfig config = new RoadSystemConfig(id);
        config.setTerrainStyle(RoadTerrainStyle.SMOOTH);
        config.setIncludeSlopeBatter(false);
        config.setIncludeShoulder(false);
        config.setIncludeBikeLane(false);
        return config;
    }

    private static RoadNetwork singleRailwayNetwork(
            String id, Vec2d start, Vec2d end, int startY, int endY) {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad(id);
        road.setWidth(5);
        road.setIncludeSidewalk(false);
        road.setCenterLineStyle(CenterLineStyle.RAIL);
        road.setMarkingMaterial("minecraft:rail");
        RoadNode a = network.createNode(start);
        RoadNode b = network.createNode(end);
        a.setManualElevation((double) startY, ManualElevationOrigin.USER);
        b.setManualElevation((double) endY, ManualElevationOrigin.USER);
        network.createEdge(a.getId(), b.getId(), List.of(start, end), road.getId());
        return network;
    }

    private static RoadGenerationResult buildSingleEdgeRail(
            RoadSystemConfig config, Vec2d start, Vec2d end, boolean reversedStorage) {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("rev-rail");
        road.setWidth(5);
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(2);
        road.setCenterLineStyle(CenterLineStyle.RAIL);
        road.setMarkingMaterial("minecraft:rail");
        RoadNode a = network.createNode(start);
        RoadNode b = network.createNode(end);
        a.setManualElevation(64.0, ManualElevationOrigin.USER);
        b.setManualElevation(64.0, ManualElevationOrigin.USER);
        road.setDesignEntryNodeId(a.getId());
        RoadEdge edge = reversedStorage
            ? network.createEdge(b.getId(), a.getId(), List.of(end, start), road.getId())
            : network.createEdge(a.getId(), b.getId(), List.of(start, end), road.getId());
        assertNotNull(edge);
        return runNetwork(network, config, new FlatTerrainSampler(64));
    }

    private static RoadGenerationResult runNetwork(
            RoadNetwork network, RoadSystemConfig config, TerrainSampler terrain) {
        RoadGenerator generator = new RoadGenerator(
            config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
        return new RoadNetworkGenerator(generator).generatePreview(network, terrain).aggregate();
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

    private static Map<BlockPos, String> sleeperMap(RoadGenerationResult result) {
        Map<BlockPos, String> map = new HashMap<>();
        for (var entry : result.placementRecords.entrySet()) {
            BlockRecord record = entry.getValue();
            if (record != null && RoadMarkingGenerator.RAIL_SLEEPER_MATERIAL.equals(record.newBlockId)) {
                map.put(entry.getKey().toImmutable(), record.newBlockId);
            }
        }
        return map;
    }

    private static void place(RoadGenerationResult result, int x, int y, int z, String id) {
        BlockPos pos = new BlockPos(x, y, z);
        result.placementRecords.put(pos, new BlockRecord(pos, "minecraft:air", id));
    }
}
