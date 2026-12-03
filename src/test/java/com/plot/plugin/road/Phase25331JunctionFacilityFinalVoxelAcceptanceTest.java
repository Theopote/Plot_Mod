package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.golden.RoadGoldenHarness;
import com.plot.plugin.road.golden.RoadGoldenScenario;
import com.plot.plugin.road.golden.RoadGoldenScenarioFactory;
import com.plot.plugin.road.model.JunctionMarkingSetting;
import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.Median;
import com.plot.plugin.road.model.section.RoadVariableCrossSections;
import com.plot.plugin.road.model.section.StationCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode;
import com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator;
import com.plot.plugin.road.pipeline.corridor.MedianSupport;
import com.plot.plugin.road.pipeline.corridor.RoadPavementSupportMaterials;
import com.plot.plugin.road.pipeline.marking.RoadRailConnectivityValidator;
import com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.5.3.3.1 — junction facility final-voxel acceptance (JFA01–JFA06).
 */
class Phase25331JunctionFacilityFinalVoxelAcceptanceTest {
    private final RoadSystemConfig config = new RoadSystemConfig("junction-facility-final-voxel");
    private final RoadGenerator generator = new RoadGenerator(
        config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
    private final RoadJunctionMarkingGenerator markings = new RoadJunctionMarkingGenerator(generator);

    @ParameterizedTest
    @EnumSource(VariableCrossSectionTransitionMode.class)
    void orthogonalRailDensifyDoesNotLeakPastOrdinarySection(VariableCrossSectionTransitionMode mode) {
        var network = new RoadNetwork();
        var junction = node(network, 0, 0);
        var east = edge(network, junction, network.createNode(new Vec2d(48, 0)));
        var west = edge(network, junction, network.createNode(new Vec2d(-48, 0)));
        var north = edge(network, junction, network.createNode(new Vec2d(0, 48)));
        for (var arm : List.of(east, west, north)) {
            network.getRoad(arm.getRoadId()).setCenterLineStyle(CenterLineStyle.RAIL);
        }
        var eastRoad = network.getRoad(east.getRoadId());
        var rail = eastRoad.getCrossSection().copy();
        var ordinary = rail.copy();
        ordinary.getMarkings().setCenterLineStyle(CenterLineStyle.NONE);
        eastRoad.setDesignEntryNodeId(junction.getId());
        eastRoad.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(3, rail),
            StationCrossSection.at(6, ordinary)), mode));

        var ground = new JunctionBlocks();
        markings.generateMarkings(ground, junction, network, List.of(east, west, north), List.of(), 64);
        var elevated = new JunctionBlocks();
        markings.generateElevatedRailwayContinuation(elevated, junction, network, List.of(east, west), 72);

        for (var blocks : List.of(ground, elevated)) {
            var rails = railVoxels(blocks);
            assertTrue(rails.stream().anyMatch(pos -> pos.getX() > 0 && pos.getX() < 6),
                "rail must still place inside the designed rail interval");
            assertTrue(rails.stream().noneMatch(pos -> pos.getX() >= 6 && Math.abs(pos.getZ()) <= 2),
                "ortho densify must not leak rails into ordinary pavement");
        }
    }

    @Test
    void shortSharedLinkKeepsIndependentFacilitiesDisjointWhileRailsMayContinue() {
        var network = new RoadNetwork();
        var a = node(network, 0, 0);
        var b = node(network, 16, 0);
        var link = edge(network, a, b);
        edge(network, a, node(network, 0, 24));
        edge(network, a, node(network, 0, -24));
        edge(network, b, node(network, 16, 24));
        edge(network, b, node(network, 16, -24));
        a.setTurnArrows(JunctionMarkingSetting.ON);
        b.setTurnArrows(JunctionMarkingSetting.ON);

        var left = new JunctionBlocks();
        var right = new JunctionBlocks();
        markings.generateStopLines(left, a, network, List.of(link), 64);
        markings.generateMarkings(left, a, network, List.of(link), List.of(), 64);
        markings.generateStopLines(right, b, network, List.of(link), 64);
        markings.generateMarkings(right, b, network, List.of(link), List.of(), 64);

        assertFalse(voxels(left).isEmpty());
        assertFalse(voxels(right).isEmpty());
        assertTrue(java.util.Collections.disjoint(voxels(left), voxels(right)),
            "stop/crosswalk/arrow footprints must not share voxels on a short link");
        assertTrue(voxels(left).stream().allMatch(pos -> pos.getX() < 8));
        assertTrue(voxels(right).stream().allMatch(pos -> pos.getX() > 8));
    }

    @ParameterizedTest
    @CsvSource({"45,4", "60,5"})
    void skewAndCornerVariantsStillEmitOwnedFacilities(int angle, int radius) {
        var network = new RoadNetwork();
        var junction = node(network, 0, 0);
        junction.setCornerRadius((double) radius);
        junction.setTurnArrows(JunctionMarkingSetting.ON);
        var arms = List.of(
            edge(network, junction, network.createNode(new Vec2d(40, 0))),
            edge(network, junction, network.createNode(new Vec2d(-40, 0))),
            edge(network, junction, network.createNode(new Vec2d(
                40 * Math.cos(Math.toRadians(angle)),
                40 * Math.sin(Math.toRadians(angle))))));
        network.getRoad(arms.get(2).getRoadId()).setWidth(11);
        var blocks = new JunctionBlocks();
        markings.generateStopLines(blocks, junction, network, arms, 64);
        markings.generateMarkings(blocks, junction, network, arms, List.of(), 64);
        // JFB05: compare raw primitive voxel list against unique set to detect duplicate placement.
        var placed = markingVoxelList(blocks);
        assertFalse(placed.isEmpty());
        assertEquals(Set.copyOf(placed).size(), placed.size(),
            "independent junction facilities must not emit duplicate marking voxels");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void reverseStorageAsymmetricRailKeepsLocalOffsets(boolean reverse) {
        var network = new RoadNetwork();
        var junction = node(network, 0, 0);
        var leaf = network.createNode(new Vec2d(40, 0));
        var edge = reverse ? edge(network, leaf, junction) : edge(network, junction, leaf);
        var road = network.getRoad(edge.getRoadId());
        road.setLaneCount(2);
        road.setCenterLineStyle(CenterLineStyle.RAIL);
        var first = road.getCrossSection();
        first.getCarriageway().setLaneWidthAt(0, 2);
        first.getCarriageway().setLaneWidthAt(1, 6);
        first.getCarriageway().syncDerivedWidth(CenterLineStyle.RAIL, false, 0);
        var second = first.copy();
        second.getCarriageway().setLaneWidthAt(0, 6);
        second.getCarriageway().setLaneWidthAt(1, 2);
        second.getCarriageway().syncDerivedWidth(CenterLineStyle.RAIL, false, 0);
        road.setDesignEntryNodeId(junction.getId());
        road.setVariableCrossSections(new RoadVariableCrossSections(
            List.of(StationCrossSection.at(4, second)), VariableCrossSectionTransitionMode.STEP));
        var blocks = new JunctionBlocks();
        markings.generateElevatedRailwayContinuation(blocks, junction, network, List.of(edge), 72);
        var rails = railVoxels(blocks);
        assertTrue(rails.stream().anyMatch(pos -> pos.getX() == 1 && pos.getZ() == -2), () -> rails.toString());
        assertTrue(rails.stream().anyMatch(pos -> pos.getX() >= 5 && pos.getZ() == 2), () -> rails.toString());
    }

    @Test
    void productionElevatedRailSitsOnUpperPavementEvenNearRampStations() {
        var fixture = RoadGoldenScenarioFactory.r11GradeSeparated();
        var elevated = fixture.network().getRoad("ns");
        elevated.setCenterLineStyle(CenterLineStyle.RAIL);
        // Oppose end elevations so the elevated corridor has approach slope into the deck.
        for (var edge : fixture.network().getEdges().values()) {
            if (!"ns".equals(edge.getRoadId())) {
                continue;
            }
            var start = fixture.network().getNode(edge.getStartNodeId());
            var end = fixture.network().getNode(edge.getEndNodeId());
            if (start != null && Math.abs(start.getPosition().y) >= 19) {
                start.setManualElevation(70.0, ManualElevationOrigin.USER);
            }
            if (end != null && Math.abs(end.getPosition().y) >= 19) {
                end.setManualElevation(70.0, ManualElevationOrigin.USER);
            }
        }
        var result = RoadGoldenHarness.run(fixture).preview().aggregate();
        // JFB04: confirm upper road actually contains sloped ramp elevations, not just flat deck.
        var upperEdgeIds = fixture.network().getEdges().values().stream()
            .filter(e -> "ns".equals(e.getRoadId()))
            .map(RoadEdge::getId)
            .collect(Collectors.toSet());
        var upperSurfaceYs = result.expectedRoadSurfaces.values().stream()
            .filter(s -> upperEdgeIds.contains(s.roadId()) && s.isCarriageway())
            .map(s -> s.position().getY())
            .collect(Collectors.toSet());
        assertTrue(upperSurfaceYs.size() >= 2,
            "scenario must include actual ramp elevation changes, got Ys=" + upperSurfaceYs);

        var tracks = result.placementRecords.entrySet().stream()
            .filter(entry -> RoadRailShapeResolver.isRailBlockId(entry.getValue().newBlockId))
            .map(java.util.Map.Entry::getKey)
            .toList();
        assertFalse(tracks.isEmpty(), "elevated rail must place");

        var railYs = tracks.stream().map(BlockPos::getY).collect(Collectors.toSet());
        assertTrue(railYs.size() >= 2,
            "elevated rail corridor must span multiple ramp elevations, got Ys=" + railYs);

        // JFB04: verify EVERY rail block sits on evidenced, load-bearing upper-road pavement.
        for (var pos : tracks) {
            assertEquals(RoadSolidLayer.MARKING, result.placementLayers.get(pos),
                "rail must be on MARKING layer at " + pos);
            var below = pos.down();
            var belowRecord = result.placementRecords.get(below);
            assertNotNull(belowRecord, "rail must have placed support block below at " + pos);
            assertFalse(RoadPavementSupportMaterials.isNonLoadBearingId(belowRecord.newBlockId),
                "rail support must be load-bearing at " + pos + ", got " + belowRecord.newBlockId);
            assertFalse(RoadRailShapeResolver.isRailBlockId(belowRecord.newBlockId),
                "rail must not sit on another rail at " + pos);

            var supportLayer = result.placementLayers.get(below);
            assertTrue(supportLayer == RoadSolidLayer.ROAD
                    || supportLayer == RoadSolidLayer.BRIDGE
                    || supportLayer == RoadSolidLayer.MARKING,
                "rail support layer must be ROAD/BRIDGE/MARKING at " + pos + ", got " + supportLayer);

            var support = result.expectedRoadSurfaces.get(below);
            assertNotNull(support, "rail must sit on evidenced expected road surface at " + pos);
            assertTrue(support.isCarriageway(), "rail must sit on carriageway surface at " + pos);
            assertTrue(upperEdgeIds.contains(support.roadId()),
                "elevated rail must belong to upper road edges " + upperEdgeIds + " at " + pos + ", got " + support.roadId());
            assertEquals(support.position().getY() + 1, pos.getY(),
                "rail Y must match actual pavement Y+1 at " + pos);
        }
        var connectivity = RoadRailConnectivityValidator.validate(result);
        assertFalse(connectivity.hasIssues(), "elevated rail must stay connected without issues: " + connectivity);
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void medianMidLayerWrongMaterialRejectsLampSupport() {
        var fixture = RoadGoldenScenarioFactory.r01StraightFlat();
        var road = fixture.network().getRoads().values().iterator().next();
        road.setLaneCount(2);
        road.setCenterLineStyle(CenterLineStyle.DOUBLE_SOLID);
        road.getCrossSection().setMedian(new Median(true, 2, 3, "minecraft:stone_bricks"));
        var result = RoadGoldenHarness.run(fixture).preview().aggregate();
        var top = result.expectedRoadSurfaces.values().stream()
            .filter(cell -> cell.layer() == RoadSolidLayer.MEDIAN)
            .filter(cell -> {
                var below = result.expectedRoadSurfaces.get(cell.position().down());
                return below != null && below.layer() == RoadSolidLayer.MEDIAN;
            })
            .findFirst()
            .orElseThrow();
        BlockPos mid = top.position().down();
        var midDesign = result.expectedRoadSurfaces.get(mid);
        assertNotNull(midDesign);
        assertEquals(RoadSolidLayer.MEDIAN, midDesign.layer());
        assertNotNull(MedianSupport.pavementBelow(result, top));

        result.placementRecords.put(mid, new BlockRecord(mid, midDesign.materialId(), "minecraft:dirt"));
        assertNull(MedianSupport.pavementBelow(result, top),
            "wrong mid-layer material must fail intact median support");
    }

    @Test
    void curvedNearJunctionsKeepIndependentFacilityFootprints() {
        var network = new RoadNetwork();
        var a = node(network, 0, 0);
        var b = node(network, 20, 10);
        a.setCornerRadius(3.0);
        b.setCornerRadius(6.0);
        var road = network.createRoad();
        road.setWidth(10);
        var link = network.createEdge(a.getId(), b.getId(), List.of(
            a.getPosition(), new Vec2d(8, 1), new Vec2d(14, 9), b.getPosition()), road.getId());
        edge(network, a, network.createNode(new Vec2d(0, 28)));
        edge(network, a, network.createNode(new Vec2d(0, -28)));
        edge(network, b, network.createNode(new Vec2d(20, 34)));
        edge(network, b, network.createNode(new Vec2d(20, -14)));
        var left = new JunctionBlocks();
        var right = new JunctionBlocks();
        markings.generateStopLines(left, a, network, List.of(link), 64);
        markings.generateMarkings(left, a, network, List.of(link), List.of(), 64);
        markings.generateStopLines(right, b, network, List.of(link), 64);
        markings.generateMarkings(right, b, network, List.of(link), List.of(), 64);
        assertFalse(voxels(left).isEmpty());
        assertFalse(voxels(right).isEmpty());
        assertTrue(java.util.Collections.disjoint(voxels(left), voxels(right)));
    }

    @ParameterizedTest
    @EnumSource(VariableCrossSectionTransitionMode.class)
    void stopLinesSkipFinalVoxelsEnteringRailSectionOnWideCurve(VariableCrossSectionTransitionMode mode) {
        // JFB01: wide curved approach transitioning from ordinary to RAIL near the stop line.
        // Center of stop line stays on ordinary section, while outer lateral voxels curve into RAIL.
        var network = new RoadNetwork();
        var junction = node(network, 0, 0);
        junction.setCrosswalks(JunctionMarkingSetting.OFF);
        junction.setStopLines(JunctionMarkingSetting.ON);
        var road = network.createRoad();
        road.setWidth(14);
        road.setIncludeSidewalk(false);
        var leaf = network.createNode(new Vec2d(9, 30));
        // Stop line center sits at along ~8.0 on (0,0)->(9,0) (ordinary), while +z lateral voxels
        // at x=8 project onto (9,0)->(9,30) with station = 9 + z >= 11 (RAIL).
        var curved = network.createEdge(junction.getId(), leaf.getId(), List.of(
            new Vec2d(0, 0), new Vec2d(9, 0), leaf.getPosition()),
            road.getId());
        edge(network, junction, network.createNode(new Vec2d(-36, 0)));
        edge(network, junction, network.createNode(new Vec2d(0, -36)));

        var ordinary = road.getCrossSection().copy();
        ordinary.getMarkings().setCenterLineStyle(CenterLineStyle.NONE);
        var rail = ordinary.copy();
        rail.getMarkings().setCenterLineStyle(CenterLineStyle.RAIL);
        road.setDesignEntryNodeId(junction.getId());
        road.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(8, ordinary),
            StationCrossSection.at(10, rail)), mode));

        var stops = new JunctionBlocks();
        markings.generateStopLines(stops, junction, network, List.of(curved), 64);
        var stopVoxels = voxels(stops);
        assertFalse(stopVoxels.isEmpty(), "ordinary side of stop line must still emit voxels");
        // Ordinary side (z <= 0, station ~8) must remain while +z side (station >= 11, RAIL) must be excluded.
        assertTrue(stopVoxels.stream().anyMatch(pos -> pos.getZ() <= 0),
            "ordinary lateral side must retain stop line voxels: " + stopVoxels);
        assertTrue(stopVoxels.stream().noneMatch(pos -> pos.getZ() >= 3),
            "curved outer stop line voxels projecting into RAIL section must be excluded: " + stopVoxels);
    }

    @ParameterizedTest
    @EnumSource(VariableCrossSectionTransitionMode.class)
    void throughRailDoesNotBorrowOppositeArmOriginAuthorization(VariableCrossSectionTransitionMode mode) {
        // JFB02: west arm stays RAIL everywhere; east arm switches to ordinary at station 3 (inside wide junctionBand).
        // Wide roads (width=14) push junctionRadius > 7 so junctionBand > 4.5, exposing any unconditional band/OR leak.
        var network = new RoadNetwork();
        var junction = node(network, 0, 0);
        var east = edge(network, junction, network.createNode(new Vec2d(48, 0)));
        var west = edge(network, junction, network.createNode(new Vec2d(-48, 0)));
        var north = edge(network, junction, network.createNode(new Vec2d(0, 48)));
        for (var arm : List.of(east, west, north)) {
            var r = network.getRoad(arm.getRoadId());
            r.setWidth(14);
            r.setCenterLineStyle(CenterLineStyle.RAIL);
        }
        var eastRoad = network.getRoad(east.getRoadId());
        var rail = eastRoad.getCrossSection().copy();
        var ordinary = rail.copy();
        ordinary.getMarkings().setCenterLineStyle(CenterLineStyle.NONE);
        eastRoad.setDesignEntryNodeId(junction.getId());
        eastRoad.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(0, rail),
            StationCrossSection.at(3, ordinary)), mode));

        var ground = new JunctionBlocks();
        markings.generateMarkings(ground, junction, network, List.of(east, west, north), List.of(), 64);
        var elevated = new JunctionBlocks();
        markings.generateElevatedRailwayContinuation(elevated, junction, network, List.of(east, west), 72);

        for (var blocks : List.of(ground, elevated)) {
            var rails = railVoxels(blocks);
            assertTrue(rails.stream().anyMatch(pos -> pos.getX() < 0),
                "west rail arm must keep legitimate rails");
            assertTrue(rails.stream().anyMatch(pos -> pos.getX() >= 0 && pos.getX() < 3),
                "east rail interval before cutoff must still place rails");
            assertTrue(rails.stream().noneMatch(pos -> pos.getX() >= 3 && Math.abs(pos.getZ()) <= 2),
                "east ordinary section must not borrow west arm's RAIL authorization or junctionBand: " + rails);
        }
    }

    @ParameterizedTest
    @EnumSource(VariableCrossSectionTransitionMode.class)
    void skewDiagonalOrthoRailStaysFourAdjacentAndBoundedAtCutoff(VariableCrossSectionTransitionMode mode) {
        // JFB03: 45-degree diagonal rail arm forces world-space orthogonal corner insertion.
        // Switching RAIL -> ordinary at station 7 tests filtering without leaving diagonal breaks or leaks.
        var network = new RoadNetwork();
        var junction = node(network, 0, 0);
        var diagEnd = network.createNode(new Vec2d(36, 36));
        var diag = edge(network, junction, diagEnd);
        var west = edge(network, junction, network.createNode(new Vec2d(-36, 0)));
        var south = edge(network, junction, network.createNode(new Vec2d(0, -36)));
        for (var arm : List.of(diag, west, south)) {
            network.getRoad(arm.getRoadId()).setCenterLineStyle(CenterLineStyle.RAIL);
        }
        var diagRoad = network.getRoad(diag.getRoadId());
        var rail = diagRoad.getCrossSection().copy();
        var ordinary = rail.copy();
        ordinary.getMarkings().setCenterLineStyle(CenterLineStyle.NONE);
        diagRoad.setDesignEntryNodeId(junction.getId());
        diagRoad.setVariableCrossSections(new RoadVariableCrossSections(List.of(
            StationCrossSection.at(0, rail),
            StationCrossSection.at(7, ordinary)), mode));

        var elevated = new JunctionBlocks();
        markings.generateElevatedRailwayContinuation(elevated, junction, network, List.of(diag), 72);
        var rails = railVoxels(elevated);
        assertTrue(rails.size() >= 3, "diagonal rail approach must emit multi-voxel orthogonal chain: " + rails);
        // Must contain actual orthogonal corner step (x != z) proving diagonal densify ran.
        assertTrue(rails.stream().anyMatch(pos -> pos.getX() != pos.getZ()),
            "diagonal path must include orthogonalized corner voxels: " + rails);
        // Verify strict 4-adjacency along the emitted sequence (no broken rail gap after filtering).
        for (int i = 1; i < rails.size(); i++) {
            BlockPos prev = rails.get(i - 1);
            BlockPos curr = rails.get(i);
            int manhattan = Math.abs(curr.getX() - prev.getX()) + Math.abs(curr.getZ() - prev.getZ());
            assertTrue(manhattan <= 1,
                "filtered diagonal rail path must remain 4-adjacent between " + prev + " and " + curr);
        }
        // Verify no voxel leaked past station 7 (along 45 deg, (x+z)/sqrt(2) >= 7).
        for (BlockPos pos : rails) {
            double projectedStation = (pos.getX() + pos.getZ()) / Math.sqrt(2.0);
            assertTrue(projectedStation < 7.0 + 1e-6,
                "diagonal rail must not leak past cutoff station 7: " + pos);
        }
    }

    @Test
    void productionTwoAdjacentJunctionsMergeCleanlyWithIndependentAndContinuousFacilities() {
        // JFB05: full-network merge of two adjacent junctions with stop/crosswalk/arrow + continued markings.
        var flat = RoadGoldenScenarioFactory.r04CrossJunction();
        var network = new RoadNetwork();
        var a = node(network, 0, 0);
        var b = node(network, 28, 0);
        for (var j : List.of(a, b)) {
            j.setStopLines(JunctionMarkingSetting.ON);
            j.setCrosswalks(JunctionMarkingSetting.ON);
            j.setTurnArrows(JunctionMarkingSetting.ON);
            j.setContinuedMarkings(JunctionMarkingSetting.ON);
        }
        var link = edge(network, a, b);
        network.getRoad(link.getRoadId()).setCenterLineStyle(CenterLineStyle.SINGLE_DASHED);
        edge(network, a, network.createNode(new Vec2d(-28, 0)));
        edge(network, a, network.createNode(new Vec2d(0, 28)));
        edge(network, a, network.createNode(new Vec2d(0, -28)));
        edge(network, b, network.createNode(new Vec2d(56, 0)));
        edge(network, b, network.createNode(new Vec2d(28, 28)));
        edge(network, b, network.createNode(new Vec2d(28, -28)));

        var fixture = new RoadGoldenScenario(
            "P25332-two-junctions", "two adjacent junctions full-network merge",
            network, flat.terrain(), flat.config());
        var result = RoadGoldenHarness.run(fixture).preview().aggregate();

        var ownedA = result.surfaceOverlayAuthorizations.values().stream()
            .filter(auth -> auth.ownerId().equals("junction:" + a.getId()))
            .map(auth -> auth.position())
            .collect(Collectors.toSet());
        var ownedB = result.surfaceOverlayAuthorizations.values().stream()
            .filter(auth -> auth.ownerId().equals("junction:" + b.getId()))
            .map(auth -> auth.position())
            .collect(Collectors.toSet());
        assertFalse(ownedA.isEmpty(), "junction A must emit owned markings in full merge");
        assertFalse(ownedB.isEmpty(), "junction B must emit owned markings in full merge");
        assertTrue(java.util.Collections.disjoint(ownedA, ownedB),
            "adjacent junctions must not claim overlapping overlay voxels");
        // Verify both junctions' facilities sit on valid expected road surfaces.
        for (var pos : ownedA) {
            assertEquals(RoadSolidLayer.MARKING, result.placementLayers.get(pos));
            assertNotNull(result.expectedRoadSurfaces.get(pos));
        }
        for (var pos : ownedB) {
            assertEquals(RoadSolidLayer.MARKING, result.placementLayers.get(pos));
            assertNotNull(result.expectedRoadSurfaces.get(pos));
        }
        // Verify continuous centerline marking still exists on the shared link around midpoint X=14.
        boolean midpointMarked = result.placementLayers.entrySet().stream()
            .anyMatch(e -> e.getValue() == RoadSolidLayer.MARKING
                && Math.abs(e.getKey().getX() - 14) <= 4
                && Math.abs(e.getKey().getZ()) <= 1);
        assertTrue(midpointMarked, "continuous markings must remain present across shared link midpoint");
        assertFalse(FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    private static RoadNode node(RoadNetwork network, int x, int z) {
        var node = network.createNode(new Vec2d(x, z));
        node.setCrosswalks(JunctionMarkingSetting.ON);
        node.setStopLines(JunctionMarkingSetting.ON);
        node.setTurnArrows(JunctionMarkingSetting.OFF);
        node.setContinuedMarkings(JunctionMarkingSetting.OFF);
        return node;
    }

    private static RoadEdge edge(RoadNetwork network, RoadNode a, RoadNode b) {
        var road = network.createRoad();
        road.setWidth(7);
        return network.createEdge(a.getId(), b.getId(), List.of(a.getPosition(), b.getPosition()), road.getId());
    }

    private List<BlockPos> markingVoxelList(JunctionBlocks blocks) {
        return blocks.getSolids().primitives().stream()
            .filter(p -> p.layer() == RoadSolidLayer.MARKING)
            .map(p -> generator.toBlockPos(p.planPoint(), p.elevation()))
            .toList();
    }

    private Set<BlockPos> voxels(JunctionBlocks blocks) {
        return Set.copyOf(markingVoxelList(blocks));
    }

    private List<BlockPos> railVoxels(JunctionBlocks blocks) {
        return blocks.getSolids().primitives().stream()
            .filter(p -> RoadRailShapeResolver.isRailBlockId(p.materialId()))
            .map(p -> generator.toBlockPos(p.planPoint(), p.elevation()))
            .toList();
    }
}
