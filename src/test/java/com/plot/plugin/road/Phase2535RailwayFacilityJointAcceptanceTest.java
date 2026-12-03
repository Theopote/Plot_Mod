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

        // 45-degree diagonal: both rails and sleepers match voxel-for-voxel (RFB06).
        RoadGenerationResult diagFwd = buildSingleEdgeRail(
            config, new Vec2d(0, 0), new Vec2d(16, 16), false);
        RoadGenerationResult diagRev = buildSingleEdgeRail(
            config, new Vec2d(0, 0), new Vec2d(16, 16), true);
        assertEquals(railMap(diagFwd), railMap(diagRev), "Diagonal forward/reverse rails must match");
        Map<BlockPos, String> fwdSleepers = sleeperMap(diagFwd);
        Map<BlockPos, String> revSleepers = sleeperMap(diagRev);
        assertFalse(fwdSleepers.isEmpty());
        assertEquals(fwdSleepers, revSleepers,
            "RFB06: Diagonal forward/reverse sleepers must match voxel-for-voxel");
        for (BlockPos pos : revSleepers.keySet()) {
            ExpectedRoadSurface host = diagRev.expectedRoadSurfaces.get(pos);
            assertNotNull(host);
            assertEquals(RoadSolidLayer.ROAD, host.layer(), "Reverse-edge sleeper must stay on ROAD at " + pos);
        }

        // Sloped straight edge (RFB06): vertical profile step indices depend on profile pass direction
        // (out of scope to alter), while sleeper XZ column sets match 100% identically and every sleeper
        // seats on its own ROAD surface elevation.
        RoadGenerationResult slopedFwd = buildSingleEdgeRail(
            config, new Vec2d(0, 0), new Vec2d(20, 0), 64.0, 66.0, false);
        RoadGenerationResult slopedRev = buildSingleEdgeRail(
            config, new Vec2d(0, 0), new Vec2d(20, 0), 64.0, 66.0, true);
        var slopedFwdSleeperCols = sleeperMap(slopedFwd).keySet().stream()
            .map(p -> p.getX() + "," + p.getZ()).collect(java.util.stream.Collectors.toSet());
        var slopedRevSleeperCols = sleeperMap(slopedRev).keySet().stream()
            .map(p -> p.getX() + "," + p.getZ()).collect(java.util.stream.Collectors.toSet());
        assertFalse(slopedFwdSleeperCols.isEmpty());
        assertEquals(slopedFwdSleeperCols, slopedRevSleeperCols,
            "RFB06: Sloped forward/reverse sleeper XZ columns must match identically");
        for (BlockPos pos : sleeperMap(slopedRev).keySet()) {
            ExpectedRoadSurface host = slopedRev.expectedRoadSurfaces.get(pos);
            assertNotNull(host, "Sloped reverse sleeper must sit on expected road surface at " + pos);
            assertEquals(RoadSolidLayer.ROAD, host.layer());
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
        Map<BlockPos, String> crossRails = railMap(crossRes);
        assertTrue(crossRes.railBlockCount >= 75, "cross rails=" + crossRes.railBlockCount);
        assertNotNull(crossRes.placementRecords.get(new BlockPos(0, 65, 0)));
        assertTrue(RoadRailShapeResolver.isRailBlockId(
            crossRes.placementRecords.get(new BlockPos(0, 65, 0)).newBlockId),
            "Center crossing voxel (0,65,0) must carry a rail (through-track priority)");
        assertEquals(0, crossRes.railOrphanCount);
        assertEquals(0, crossRes.railUnsupportedCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(crossRes));
        // RFB05: Explicitly verify the winning through-track is continuous end-to-end and
        // both perpendicular arms are continuous up to ±1 from the crossing center.
        String centerSpec = crossRails.get(new BlockPos(0, 65, 0));
        boolean nsThrough = centerSpec != null && centerSpec.contains("north_south");
        if (nsThrough) {
            assertTrue(isRailPathConnected(crossRails, new BlockPos(0, 65, -20), new BlockPos(0, 65, 20)),
                "RFB05: NS through-track must be continuous from z=-20 to z=20");
            assertTrue(isRailPathConnected(crossRails, new BlockPos(-20, 65, 0), new BlockPos(-1, 65, 0)),
                "RFB05: West branch must be continuous up to (-1,65,0)");
            assertTrue(isRailPathConnected(crossRails, new BlockPos(1, 65, 0), new BlockPos(20, 65, 0)),
                "RFB05: East branch must be continuous from (1,65,0) to (20,65,0)");
        } else {
            assertTrue(isRailPathConnected(crossRails, new BlockPos(-20, 65, 0), new BlockPos(20, 65, 0)),
                "RFB05: EW through-track must be continuous from x=-20 to x=20");
            assertTrue(isRailPathConnected(crossRails, new BlockPos(0, 65, -20), new BlockPos(0, 65, -1)),
                "RFB05: North branch must be continuous up to (0,65,-1)");
            assertTrue(isRailPathConnected(crossRails, new BlockPos(0, 65, 1), new BlockPos(0, 65, 20)),
                "RFB05: South branch must be continuous from (0,65,1) to (0,65,20)");
        }
        // RFB05 negative mutation: deleting a single valid through-track rail must trigger a new break.
        int baselineCrossBreaks = crossRes.railExpectedRunBreakCount;
        BlockPos victim = nsThrough ? new BlockPos(0, 65, 10) : new BlockPos(10, 65, 0);
        crossRes.placementRecords.remove(victim);
        crossRes.placementLayers.remove(victim);
        var mutatedCrossReport = RoadRailConnectivityValidator.validate(crossRes);
        assertEquals(baselineCrossBreaks + 1, mutatedCrossReport.expectedRunBreaks(),
            "RFB05: Deleting a main through-track rail must increase expectedRunBreaks");
        assertTrue(mutatedCrossReport.hasIssues());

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
        Map<BlockPos, String> skewRails = railMap(skewRes);
        assertTrue(skewRes.railBlockCount >= 55, "skew T rails=" + skewRes.railBlockCount);
        assertEquals(0, skewRes.railOrphanCount);
        assertEquals(0, skewRes.railUnsupportedCount);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(skewRes));
        // RFB05: Main EW through-track must be continuous end-to-end; branch continuous into junction plaza.
        assertTrue(isRailPathConnected(skewRails, new BlockPos(-20, 65, 0), new BlockPos(20, 65, 0)),
            "RFB05: Skew T main EW through-track must be continuous from x=-20 to x=20");
        boolean branchReachesJunction = skewRails.keySet().stream()
            .filter(p -> p.getZ() >= 1 && p.getZ() <= 6 && p.getX() >= 1 && p.getX() <= 6)
            .anyMatch(nearJunction -> isRailPathConnected(skewRails, new BlockPos(16, 65, 16), nearJunction));
        assertTrue(branchReachesJunction,
            "RFB05: Skew T branch must be continuous from (16,65,16) into the junction approach");
        // RFB05 negative mutation: deleting a main through-track rail must be diagnosed.
        int baselineSkewBreaks = skewRes.railExpectedRunBreakCount;
        BlockPos skewVictim = new BlockPos(-10, 65, 0);
        skewRes.placementRecords.remove(skewVictim);
        skewRes.placementLayers.remove(skewVictim);
        var mutatedSkewReport = RoadRailConnectivityValidator.validate(skewRes);
        assertEquals(baselineSkewBreaks + 1, mutatedSkewReport.expectedRunBreaks(),
            "RFB05: Deleting a skew T main through-track rail must increase expectedRunBreaks");
        assertTrue(mutatedSkewReport.hasIssues());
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
    // RFB01–RFB04: Final Closure Regression Tests
    // -------------------------------------------------------------------------

    @Test
    void rfb01SharedEndpointJoinRequiresRealAtGradeTopology() {
        // 1) Topologically independent edges whose endpoints overlap at the same XZ column (Y±1)
        //    must NOT be allowed to borrow each other's endpoint rail.
        RoadGenerationResult indep = new RoadGenerationResult(0);
        indep.sameTopologyScope = (pos, edgeA, edgeB) -> false;
        for (int x = 0; x <= 3; x++) {
            indep.recordExpectedRoadSurface(new ExpectedRoadSurface(
                new BlockPos(x, 64, 0), "minecraft:stone", RoadSolidLayer.ROAD, "edge-A"));
            place(indep, x, 64, 0, "minecraft:stone");
            if (x < 3) {
                place(indep, x, 65, 0, "minecraft:rail");
            }
        }
        for (int x = 3; x <= 6; x++) {
            indep.recordExpectedRoadSurface(new ExpectedRoadSurface(
                new BlockPos(x, 65, 0), "minecraft:stone", RoadSolidLayer.ROAD, "edge-B"));
            place(indep, x, 65, 0, "minecraft:stone");
            place(indep, x, 66, 0, "minecraft:rail");
        }
        indep.addExpectedRailRun(List.of(
            new BlockPos(0, 65, 0), new BlockPos(1, 65, 0), new BlockPos(2, 65, 0), new BlockPos(3, 65, 0)),
            "edge-A");
        indep.addExpectedRailRun(List.of(
            new BlockPos(3, 66, 0), new BlockPos(4, 66, 0), new BlockPos(5, 66, 0), new BlockPos(6, 66, 0)),
            "edge-B");

        RoadRailPlacementPass.apply(indep, true);
        var indepReport = RoadRailConnectivityValidator.validate(indep);
        assertEquals(1, indepReport.expectedRunBreaks(),
            "RFB01: Topologically independent overlapping endpoints must NOT join via Y±1");
        assertTrue(indepReport.hasIssues());

        // 2) Same-edge RAIL-NONE-RAIL split endpoints must NOT join even if sameTopologyScope allows same edge.
        RoadGenerationResult sameEdge = new RoadGenerationResult(0);
        sameEdge.sameTopologyScope = (pos, edgeA, edgeB) -> edgeA.equals(edgeB);
        for (int x = 0; x <= 3; x++) {
            sameEdge.recordExpectedRoadSurface(new ExpectedRoadSurface(
                new BlockPos(x, 64, 0), "minecraft:stone", RoadSolidLayer.ROAD, "edge-same"));
            place(sameEdge, x, 64, 0, "minecraft:stone");
            if (x < 3) {
                place(sameEdge, x, 65, 0, "minecraft:rail");
            }
        }
        for (int x = 3; x <= 6; x++) {
            sameEdge.recordExpectedRoadSurface(new ExpectedRoadSurface(
                new BlockPos(x, 65, 0), "minecraft:stone", RoadSolidLayer.ROAD, "edge-same"));
            place(sameEdge, x, 65, 0, "minecraft:stone");
            place(sameEdge, x, 66, 0, "minecraft:rail");
        }
        sameEdge.addExpectedRailRun(List.of(
            new BlockPos(0, 65, 0), new BlockPos(1, 65, 0), new BlockPos(2, 65, 0), new BlockPos(3, 65, 0)),
            "edge-same");
        sameEdge.addExpectedRailRun(List.of(
            new BlockPos(3, 66, 0), new BlockPos(4, 66, 0), new BlockPos(5, 66, 0), new BlockPos(6, 66, 0)),
            "edge-same");
        RoadRailPlacementPass.apply(sameEdge, true);
        var sameEdgeReport = RoadRailConnectivityValidator.validate(sameEdge);
        assertEquals(1, sameEdgeReport.expectedRunBreaks(),
            "RFB01: Same-edge split endpoints must NOT join via shared-endpoint remap");

        // 3) Legitimate consecutive edges sharing an at-grade topology node DO join cleanly.
        RoadGenerationResult validJoin = new RoadGenerationResult(0);
        validJoin.sameTopologyScope = (pos, edgeA, edgeB) ->
            ("edge-1".equals(edgeA) && "edge-2".equals(edgeB))
                || ("edge-2".equals(edgeA) && "edge-1".equals(edgeB));
        for (int x = 0; x <= 3; x++) {
            validJoin.recordExpectedRoadSurface(new ExpectedRoadSurface(
                new BlockPos(x, 64, 0), "minecraft:stone", RoadSolidLayer.ROAD, "edge-1"));
            place(validJoin, x, 64, 0, "minecraft:stone");
            if (x < 3) {
                place(validJoin, x, 65, 0, "minecraft:rail");
            }
        }
        for (int x = 3; x <= 6; x++) {
            validJoin.recordExpectedRoadSurface(new ExpectedRoadSurface(
                new BlockPos(x, 65, 0), "minecraft:stone", RoadSolidLayer.ROAD, "edge-2"));
            place(validJoin, x, 65, 0, "minecraft:stone");
            place(validJoin, x, 66, 0, "minecraft:rail");
        }
        validJoin.addExpectedRailRun(List.of(
            new BlockPos(0, 65, 0), new BlockPos(1, 65, 0), new BlockPos(2, 65, 0), new BlockPos(3, 65, 0)),
            "edge-1");
        validJoin.addExpectedRailRun(List.of(
            new BlockPos(3, 66, 0), new BlockPos(4, 66, 0), new BlockPos(5, 66, 0), new BlockPos(6, 66, 0)),
            "edge-2");
        RoadRailPlacementPass.apply(validJoin, true);
        var validReport = RoadRailConnectivityValidator.validate(validJoin);
        assertEquals(0, validReport.expectedRunBreaks(),
            "RFB01: Legitimate consecutive edges sharing a local at-grade node must join cleanly");
        assertEquals(1, validReport.componentCount());
        assertFalse(validReport.hasIssues());
    }

    @Test
    void rfb02PhysicalFallbackScopingSeparatesAuthorizedJunctionsFromBrokenAndUnauthorizedRails() {
        // 1) Adjacent independent railways separated by 1 block (z=0 and z=1) must stay disjoint.
        RoadGenerationResult parallel = new RoadGenerationResult(0);
        for (int x = 0; x <= 4; x++) {
            place(parallel, x, 64, 0, "minecraft:stone");
            place(parallel, x, 65, 0, "minecraft:rail");
            place(parallel, x, 64, 1, "minecraft:stone");
            place(parallel, x, 65, 1, "minecraft:rail");
        }
        parallel.addExpectedRailRun(List.of(
            new BlockPos(0, 65, 0), new BlockPos(1, 65, 0), new BlockPos(2, 65, 0),
            new BlockPos(3, 65, 0), new BlockPos(4, 65, 0)), "e1");
        parallel.addExpectedRailRun(List.of(
            new BlockPos(0, 65, 1), new BlockPos(1, 65, 1), new BlockPos(2, 65, 1),
            new BlockPos(3, 65, 1), new BlockPos(4, 65, 1)), "e2");
        RoadRailPlacementPass.apply(parallel, true);
        var parallelReport = RoadRailConnectivityValidator.validate(parallel);
        assertEquals(2, parallelReport.componentCount(),
            "RFB02: Side-by-side independent railways must not be forcibly connected");
        assertEquals(0, parallelReport.expectedRunBreaks());
        assertFalse(parallelReport.hasIssues());

        // 2) Broken design run whose surviving cell sits next to another railway must NOT fall back
        //    to physical neighbors — must surface as orphan + expectedRunBreak.
        RoadGenerationResult broken = new RoadGenerationResult(0);
        for (int x = 0; x <= 3; x++) {
            place(broken, x, 64, 0, "minecraft:stone");
            place(broken, x, 65, 0, "minecraft:rail");
        }
        place(broken, 1, 64, 1, "minecraft:stone");
        place(broken, 1, 65, 1, "minecraft:rail"); // Surviving cell of a broken 3-cell run next to z=0!
        broken.addExpectedRailRun(List.of(
            new BlockPos(0, 65, 0), new BlockPos(1, 65, 0), new BlockPos(2, 65, 0), new BlockPos(3, 65, 0)), "e1");
        broken.addExpectedRailRun(List.of(
            new BlockPos(0, 65, 1), new BlockPos(1, 65, 1), new BlockPos(2, 65, 1)), "e2");
        RoadRailPlacementPass.apply(broken, true);
        var brokenReport = RoadRailConnectivityValidator.validate(broken);
        assertEquals(1, brokenReport.orphanRails(),
            "RFB02: Broken design cell must NOT borrow adjacent railway via physical fallback");
        assertEquals(1, brokenReport.expectedRunBreaks());
        assertTrue(brokenReport.hasIssues());

        // 3) Unauthorized extra rail adjacent to a designed railway must NOT connect via physical fallback.
        RoadGenerationResult extra = new RoadGenerationResult(0);
        for (int x = 0; x <= 3; x++) {
            place(extra, x, 64, 0, "minecraft:stone");
            place(extra, x, 65, 0, "minecraft:rail");
        }
        place(extra, 1, 64, 1, "minecraft:stone");
        place(extra, 1, 65, 1, "minecraft:rail"); // Unauthorized stray rail (not in expectedRailRuns or authorizedJunctionRails)
        extra.addExpectedRailRun(List.of(
            new BlockPos(0, 65, 0), new BlockPos(1, 65, 0), new BlockPos(2, 65, 0), new BlockPos(3, 65, 0)), "e1");
        RoadRailPlacementPass.apply(extra, true);
        var extraReport = RoadRailConnectivityValidator.validate(extra);
        assertEquals(1, extraReport.orphanRails(),
            "RFB02: Unauthorized extra rail must NOT fall back to physical neighbors");
        assertTrue(extraReport.hasIssues());
    }

    @Test
    void rfb03TunnelCavityRailAuthorizationRejectsUndesignedBadBedAndCrossRoadIntrusions() {
        BlockPos cavityPos = new BlockPos(10, 65, 0);
        BlockPos bedPos = cavityPos.down();

        // 1) Undesigned rail (no expectedRailRuns, no authorizedJunctionRails) on a non-railway tunnel floor.
        RoadGenerationResult undesigned = new RoadGenerationResult(0);
        undesigned.edgeId = "tunnel-edge";
        undesigned.recordExpectedTunnelCavity(cavityPos);
        undesigned.recordExpectedRoadSurface(new ExpectedRoadSurface(
            bedPos, "minecraft:stone", RoadSolidLayer.ROAD, "tunnel-edge"));
        undesigned.recordPlacementOverride(bedPos, "minecraft:stone", "minecraft:stone");
        undesigned.placementLayers.put(bedPos, RoadSolidLayer.ROAD);
        undesigned.recordPlacementOverride(cavityPos, "minecraft:air", "minecraft:rail[shape=east_west]");
        undesigned.placementLayers.put(cavityPos, RoadSolidLayer.MARKING);
        var undesignedReport = com.plot.plugin.road.pipeline.corridor.TunnelFinalVoxelValidator.validate(undesigned, null);
        assertEquals(1, undesignedReport.unclearedTunnelCavityCount(),
            "RFB03: Rail without design run or junction authority must NOT be exempted inside tunnel cavity");

        // 2) Designed rail with missing/air bed underneath must be rejected.
        RoadGenerationResult badBed = new RoadGenerationResult(0);
        badBed.edgeId = "tunnel-edge";
        badBed.recordExpectedTunnelCavity(cavityPos);
        badBed.recordExpectedRoadSurface(new ExpectedRoadSurface(
            bedPos, "minecraft:stone", RoadSolidLayer.ROAD, "tunnel-edge"));
        badBed.recordPlacementOverride(bedPos, "minecraft:stone", "minecraft:air");
        badBed.placementLayers.put(bedPos, RoadSolidLayer.TUNNEL);
        badBed.recordPlacementOverride(cavityPos, "minecraft:air", "minecraft:rail[shape=east_west]");
        badBed.placementLayers.put(cavityPos, RoadSolidLayer.MARKING);
        badBed.addExpectedRailRun(List.of(cavityPos), "tunnel-edge");
        var badBedReport = com.plot.plugin.road.pipeline.corridor.TunnelFinalVoxelValidator.validate(badBed, null);
        assertEquals(1, badBedReport.unclearedTunnelCavityCount(),
            "RFB03: Rail over air/missing bed must NOT be exempted inside tunnel cavity");

        // 3) Cross-road railway intruding into an independent tunnel's cavity in BOTH merge orders.
        for (boolean tunnelFirst : new boolean[]{true, false}) {
            RoadGenerationResult tunnelEdge = new RoadGenerationResult(0);
            tunnelEdge.edgeId = "tunnel-A";
            tunnelEdge.recordExpectedTunnelCavity(cavityPos);
            tunnelEdge.recordExpectedRoadSurface(new ExpectedRoadSurface(
                bedPos, "minecraft:stone", RoadSolidLayer.ROAD, "tunnel-A"));
            tunnelEdge.recordPlacementOverride(bedPos, "minecraft:stone", "minecraft:stone");
            tunnelEdge.placementLayers.put(bedPos, RoadSolidLayer.ROAD);
            tunnelEdge.recordPlacementOverride(cavityPos, "minecraft:stone", "minecraft:air");
            tunnelEdge.placementLayers.put(cavityPos, RoadSolidLayer.TUNNEL);

            RoadGenerationResult railEdge = new RoadGenerationResult(0);
            railEdge.edgeId = "rail-B";
            railEdge.recordPlacementOverride(cavityPos, "minecraft:air", "minecraft:rail[shape=east_west]");
            railEdge.placementLayers.put(cavityPos, RoadSolidLayer.MARKING);
            railEdge.addExpectedRailRun(List.of(cavityPos), "rail-B");

            RoadGenerationResult agg = new RoadGenerationResult(0);
            agg.sameTopologyScope = (p, a, b) -> a.equals(b);
            if (tunnelFirst) {
                agg.mergeFrom(tunnelEdge);
                agg.mergeFrom(railEdge);
            } else {
                agg.mergeFrom(railEdge);
                agg.mergeFrom(tunnelEdge);
            }
            var report = com.plot.plugin.road.pipeline.corridor.TunnelFinalVoxelValidator.validate(agg, null);
            assertEquals(1, report.unclearedTunnelCavityCount(),
                "RFB03: Cross-road rail intrusion must be reported regardless of merge order (tunnelFirst=" + tunnelFirst + ")");
        }
    }

    @Test
    void rfb04UShapedSelfApproachingPathRespectsLocalRailIntervalWithoutCrossLegHijack() {
        RoadNetwork network = new RoadNetwork();
        Road uRoad = network.createRoad("u-turn-rail");
        uRoad.setWidth(3);
        uRoad.setIncludeSidewalk(false);
        uRoad.setCenterLineStyle(CenterLineStyle.RAIL);
        uRoad.setMarkingMaterial("minecraft:rail");

        RoadCrossSection railSection = uRoad.getCrossSection().copy();
        railSection.getMarkings().setCenterLineStyle(CenterLineStyle.RAIL);
        railSection.getMarkings().setMaterial("minecraft:rail");
        RoadCrossSection plainSection = uRoad.getCrossSection().copy();
        plainSection.getMarkings().setCenterLineStyle(CenterLineStyle.NONE);
        plainSection.getMarkings().setLaneDividers(false);

        RoadNode start = network.createNode(new Vec2d(0, 0));
        RoadNode end = network.createNode(new Vec2d(0, 6));
        start.setManualElevation(64.0, ManualElevationOrigin.USER);
        end.setManualElevation(64.0, ManualElevationOrigin.USER);
        uRoad.setDesignEntryNodeId(start.getId());
        // Outbound leg (0,0)->(20,0) is RAIL; turn (20,0)->(20,6) and nearby return leg (20,6)->(0,6) are NONE.
        uRoad.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(0.0, railSection),
            StationCrossSection.at(18.0, plainSection)), VariableCrossSectionTransitionMode.STEP));
        network.createEdge(
            start.getId(), end.getId(),
            List.of(new Vec2d(0, 0), new Vec2d(20, 0), new Vec2d(20, 6), new Vec2d(0, 6)),
            uRoad.getId());

        RoadGenerationResult result = runNetwork(network, baseConfig("rfb04-u-turn"), new FlatTerrainSampler(64));
        Map<BlockPos, String> rails = railMap(result);
        Map<BlockPos, String> sleepers = sleeperMap(result);

        assertTrue(rails.keySet().stream().anyMatch(p -> p.getZ() == 0 && p.getX() >= 2 && p.getX() <= 16),
            "Outbound RAIL leg must place rails");
        assertTrue(rails.keySet().stream().noneMatch(p -> p.getZ() >= 4),
            "RFB04: Return NONE leg must NOT receive rails via cross-leg nearest-segment projection");
        assertTrue(sleepers.keySet().stream().noneMatch(p -> p.getZ() >= 4),
            "RFB04: Return NONE leg must NOT receive sleepers via cross-leg projection");
        assertEquals(0, result.railExpectedRunBreakCount);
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
        return buildSingleEdgeRail(config, start, end, 64.0, 64.0, reversedStorage);
    }

    private static RoadGenerationResult buildSingleEdgeRail(
            RoadSystemConfig config, Vec2d start, Vec2d end, double startY, double endY, boolean reversedStorage) {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("rev-rail");
        road.setWidth(5);
        road.setIncludeSidewalk(true);
        road.setSidewalkWidth(2);
        road.setCenterLineStyle(CenterLineStyle.RAIL);
        road.setMarkingMaterial("minecraft:rail");
        RoadNode a = network.createNode(start);
        RoadNode b = network.createNode(end);
        a.setManualElevation(startY, ManualElevationOrigin.USER);
        b.setManualElevation(endY, ManualElevationOrigin.USER);
        road.setDesignEntryNodeId(a.getId());
        RoadEdge edge = reversedStorage
            ? network.createEdge(b.getId(), a.getId(), List.of(end, start), road.getId())
            : network.createEdge(a.getId(), b.getId(), List.of(start, end), road.getId());
        assertNotNull(edge);
        return runNetwork(network, config, new FlatTerrainSampler(64));
    }

    private static boolean isRailPathConnected(Map<BlockPos, String> rails, BlockPos start, BlockPos goal) {
        if (!rails.containsKey(start) || !rails.containsKey(goal)) {
            return false;
        }
        java.util.Queue<BlockPos> queue = new java.util.ArrayDeque<>();
        java.util.Set<BlockPos> visited = new java.util.HashSet<>();
        queue.add(start);
        visited.add(start);
        while (!queue.isEmpty()) {
            BlockPos cur = queue.poll();
            if (cur.equals(goal)) {
                return true;
            }
            String shape = rails.get(cur);
            for (RoadRailShapeResolver.Cardinal dir : RoadRailShapeResolver.Cardinal.values()) {
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos next = switch (dir) {
                        case NORTH -> new BlockPos(cur.getX(), cur.getY() + dy, cur.getZ() - 1);
                        case SOUTH -> new BlockPos(cur.getX(), cur.getY() + dy, cur.getZ() + 1);
                        case EAST -> new BlockPos(cur.getX() + 1, cur.getY() + dy, cur.getZ());
                        case WEST -> new BlockPos(cur.getX() - 1, cur.getY() + dy, cur.getZ());
                    };
                    if (visited.contains(next) || !rails.containsKey(next)) {
                        continue;
                    }
                    if (RoadRailShapeResolver.mutuallyConnected(shape, dir, rails.get(next), dy)) {
                        visited.add(next);
                        queue.add(next);
                    }
                }
            }
        }
        return false;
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
