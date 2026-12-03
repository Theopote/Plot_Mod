package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.JunctionMarkingSetting;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.solid.RoadSolidLayer;
import com.plot.test.world.IdentityCoordinateService;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class Phase2533JunctionFacilityJointAcceptanceTest {
    private final RoadSystemConfig config = new RoadSystemConfig("junction-facility-joint");
    private final RoadGenerator generator = new RoadGenerator(
        config, IdentityCoordinateService.INSTANCE, BlockProjectionHandler.getInstance());
    private final RoadJunctionMarkingGenerator markings = new RoadJunctionMarkingGenerator(generator);

    @Test
    void sameApproachKeepsClearGapsBetweenCrosswalkAndStopLine() {
        var network = new RoadNetwork();
        var junction = node(network, 0, 0);
        var east = node(network, 40, 0);
        var edge = edge(network, junction, east);
        var stops = new JunctionBlocks();
        markings.generateStopLines(stops, junction, network, List.of(edge), 64);
        var crossing = new JunctionBlocks();
        markings.generateMarkings(crossing, junction, network, List.of(edge), List.of(), 64);
        var stripeXs = new TreeSet<Integer>();
        voxels(crossing).forEach(pos -> stripeXs.add(pos.getX()));
        assertEquals(4, stripeXs.size());
        Integer previous = null;
        for (int x : stripeXs) {
            if (previous != null) assertEquals(2, x - previous);
            previous = x;
        }
        var stop = voxels(stops);
        assertFalse(stop.isEmpty());
        assertTrue(stop.stream().allMatch(pos -> pos.getX() >= stripeXs.last() + 2));
        assertTrue(java.util.Collections.disjoint(stop, voxels(crossing)));
    }

    @Test
    void shortSharedLinkReservesSeparateSpaceForBothJunctions() {
        var network = new RoadNetwork();
        var a = node(network, 0, 0);
        var b = node(network, 14, 0);
        var link = edge(network, a, b);
        edge(network, a, node(network, 0, 24));
        edge(network, a, node(network, 0, -24));
        edge(network, b, node(network, 14, 24));
        edge(network, b, node(network, 14, -24));
        var left = new JunctionBlocks();
        var right = new JunctionBlocks();
        for (var junction : List.of(a, b)) {
            var blocks = junction == a ? left : right;
            markings.generateStopLines(blocks, junction, network, List.of(link), 64);
            markings.generateMarkings(blocks, junction, network, List.of(link), List.of(), 64);
        }
        var leftCells = voxels(left);
        var rightCells = voxels(right);
        assertFalse(leftCells.isEmpty());
        assertFalse(rightCells.isEmpty());
        assertTrue(leftCells.stream().allMatch(pos -> pos.getX() < 7));
        assertTrue(rightCells.stream().allMatch(pos -> pos.getX() > 7));
        assertTrue(java.util.Collections.disjoint(leftCells, rightCells));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode.class)
    void stripesUseLocalRailStateEvenWhenStopLineIsOnAnOrdinarySection(
            com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode mode) {
        var network = new RoadNetwork();
        var junction = node(network, 0, 0);
        var edge = edge(network, junction, node(network, 40, 0));
        var road = network.getRoad(edge.getRoadId());
        var normal = road.getCrossSection().copy();
        var rail = normal.copy();
        rail.getMarkings().setCenterLineStyle(com.plot.plugin.road.model.section.CenterLineStyle.RAIL);
        road.setDesignEntryNodeId(junction.getId());
        road.setVariableCrossSections(new com.plot.plugin.road.model.section.RoadVariableCrossSections(List.of(
            com.plot.plugin.road.model.section.StationCrossSection.at(3, normal),
            com.plot.plugin.road.model.section.StationCrossSection.at(5, rail),
            com.plot.plugin.road.model.section.StationCrossSection.at(8, rail),
            com.plot.plugin.road.model.section.StationCrossSection.at(9, normal)), mode));
        var crossing = new JunctionBlocks();
        markings.generateMarkings(crossing, junction, network, List.of(edge), List.of(), 64);
        Set<BlockPos> cells = voxels(crossing);
        assertFalse(cells.isEmpty());
        assertTrue(cells.stream().noneMatch(pos -> pos.getX() >= 5 && pos.getX() <= 8));
        var stop = new JunctionBlocks();
        markings.generateStopLines(stop, junction, network, List.of(edge), 64);
        assertFalse(voxels(stop).isEmpty());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"30,3", "60,6"})
    void skewApproachesWithDifferentWidthsKeepStopAndCrossingVoxelsSeparate(int angle, int radius) {
        var network = new RoadNetwork();
        var junction = node(network, 0, 0);
        junction.setCornerRadius((double) radius);
        var axis = edge(network, junction, node(network, 45, 0));
        double radians = Math.toRadians(angle);
        var skewEnd = network.createNode(new Vec2d(45 * Math.cos(radians), 45 * Math.sin(radians)));
        var skew = edge(network, junction, skewEnd);
        network.getRoad(skew.getRoadId()).setWidth(10);
        var arms = List.of(axis, skew);
        var stops = new JunctionBlocks();
        var all = new JunctionBlocks();
        markings.generateStopLines(stops, junction, network, arms, 64);
        markings.generateStopLines(all, junction, network, arms, 64);
        markings.generateMarkings(all, junction, network, arms, List.of(), 64);
        var placed = all.getSolids().primitives().stream()
            .filter(primitive -> primitive.layer() == RoadSolidLayer.MARKING)
            .map(primitive -> generator.toBlockPos(primitive.planPoint(), primitive.elevation())).toList();
        assertFalse(voxels(stops).isEmpty());
        assertTrue(placed.size() > voxels(stops).size());
        assertEquals(Set.copyOf(placed).size(), placed.size());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode.class)
    void turnoutAndElevatedRailsStopAtTheFirstOrdinarySection(
            com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode mode) {
        var network = new RoadNetwork();
        var junction = node(network, 0, 0);
        var east = edge(network, junction, network.createNode(new Vec2d(40, 0)));
        var west = edge(network, junction, network.createNode(new Vec2d(-40, 0)));
        var north = edge(network, junction, network.createNode(new Vec2d(0, 40)));
        for (var arm : List.of(east, west, north)) {
            var road = network.getRoad(arm.getRoadId());
            road.setCenterLineStyle(com.plot.plugin.road.model.section.CenterLineStyle.RAIL);
        }
        var eastRoad = network.getRoad(east.getRoadId());
        var rail = eastRoad.getCrossSection().copy();
        var ordinary = rail.copy();
        ordinary.getMarkings().setCenterLineStyle(com.plot.plugin.road.model.section.CenterLineStyle.NONE);
        eastRoad.setDesignEntryNodeId(junction.getId());
        eastRoad.setVariableCrossSections(new com.plot.plugin.road.model.section.RoadVariableCrossSections(List.of(
            com.plot.plugin.road.model.section.StationCrossSection.at(2, rail),
            com.plot.plugin.road.model.section.StationCrossSection.at(4, ordinary)), mode));
        var ground = new JunctionBlocks();
        markings.generateMarkings(ground, junction, network, List.of(east, west, north), List.of(), 64);
        var elevated = new JunctionBlocks();
        markings.generateElevatedRailwayContinuation(elevated, junction, network, List.of(east, west), 72);
        for (var blocks : List.of(ground, elevated)) {
            var rails = blocks.getSolids().primitives().stream().filter(p ->
                com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver.isRailBlockId(p.materialId()))
                .map(p -> generator.toBlockPos(p.planPoint(), p.elevation())).toList();
            assertTrue(rails.stream().anyMatch(pos -> pos.getX() > 0 && pos.getX() < 4));
            assertTrue(rails.stream().noneMatch(pos -> pos.getX() >= 4 && Math.abs(pos.getZ()) <= 1));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void productionMergeKeepsJunctionMarkingsOnOwnedPavement(boolean tJunction) {
        var fixture = tJunction ? com.plot.plugin.road.golden.RoadGoldenScenarioFactory.r03TJunction()
            : com.plot.plugin.road.golden.RoadGoldenScenarioFactory.r04CrossJunction();
        var network = fixture.network();
        var junction = network.getNodes().values().stream().filter(n -> n.getDegree() >= 3).findFirst().orElseThrow();
        junction.setStopLines(JunctionMarkingSetting.ON);
        junction.setCrosswalks(JunctionMarkingSetting.ON);
        junction.setTurnArrows(JunctionMarkingSetting.ON);
        var result = com.plot.plugin.road.golden.RoadGoldenHarness.run(fixture).preview().aggregate();
        var owned = result.surfaceOverlayAuthorizations.values().stream()
            .filter(auth -> auth.ownerId().equals("junction:" + junction.getId()))
            .map(auth -> auth.position()).toList();
        assertFalse(owned.isEmpty());
        for (var pos : owned) {
            assertEquals(RoadSolidLayer.MARKING, result.placementLayers.get(pos));
            assertNotNull(result.expectedRoadSurfaces.get(pos));
            assertNotNull(result.placementRecords.get(pos));
            assertFalse(result.expectedTunnelCavity.contains(pos));
        }
        assertFalse(com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator.hasBlockingIssues(result));
    }

    @Test
    void excludedUpperSidewalkDoesNotShiftLowerStopLines() {
        var network = new RoadNetwork();
        var junction = node(network, 0, 0);
        junction.setCrosswalks(JunctionMarkingSetting.AUTO);
        var lower = List.of(edge(network, junction, network.createNode(new Vec2d(-40, 0))),
            edge(network, junction, network.createNode(new Vec2d(40, 0))),
            edge(network, junction, network.createNode(new Vec2d(0, -40))));
        var upper = edge(network, junction, network.createNode(new Vec2d(0, 40)));
        network.getRoads().values().forEach(road -> road.setIncludeSidewalk(false));
        var before = new JunctionBlocks();
        markings.generateStopLines(before, junction, network, lower, 64);
        network.getRoad(upper.getRoadId()).setIncludeSidewalk(true);
        var after = new JunctionBlocks();
        markings.generateStopLines(after, junction, network, lower, 64);
        assertFalse(voxels(before).isEmpty());
        assertEquals(voxels(before), voxels(after));
    }

    @Test
    void curvedSharedLinkKeepsFullVoxelFootprintsSeparate() {
        var network = new RoadNetwork();
        var a = node(network, 0, 0);
        var b = node(network, 18, 8);
        a.setCornerRadius(2.0);
        b.setCornerRadius(5.0);
        var road = network.createRoad();
        road.setWidth(12);
        var link = network.createEdge(a.getId(), b.getId(), List.of(
            a.getPosition(), new Vec2d(8, 0), new Vec2d(10, 8), b.getPosition()), road.getId());
        edge(network, a, network.createNode(new Vec2d(0, 24)));
        edge(network, a, network.createNode(new Vec2d(0, -24)));
        edge(network, b, network.createNode(new Vec2d(18, 32)));
        edge(network, b, network.createNode(new Vec2d(18, -16)));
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

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"30,3", "60,6"})
    void productionSlopedSkewJunctionKeepsTheSameDesignedPavementWithMarkings(int angle, int radius) {
        var flat = com.plot.plugin.road.golden.RoadGoldenScenarioFactory.r04CrossJunction();
        var network = new RoadNetwork();
        var center = node(network, 0, 0);
        center.setManualElevation(64.0);
        center.setCornerRadius((double) radius);
        double rad = Math.toRadians(angle);
        int arm = 0;
        for (var endpoint : List.of(new Vec2d(55, 0), new Vec2d(-55, 0),
                new Vec2d(55 * Math.cos(rad), 55 * Math.sin(rad)),
                new Vec2d(-55 * Math.cos(rad), -55 * Math.sin(rad)))) {
            var leaf = network.createNode(endpoint);
            leaf.setManualElevation(arm % 2 == 0 ? 67.0 : 61.0);
            var edge = edge(network, center, leaf);
            network.getRoad(edge.getRoadId()).setWidth(arm < 2 ? 7 : 11);
            arm++;
        }
        var fixture = new com.plot.plugin.road.golden.RoadGoldenScenario(
            "P2533-skew-slope", "skew junction with opposed slopes", network, flat.terrain(), flat.config());
        center.setTurnArrows(JunctionMarkingSetting.ON);
        var marked = com.plot.plugin.road.golden.RoadGoldenHarness.run(fixture).preview().aggregate();
        center.setTurnArrows(JunctionMarkingSetting.OFF);
        center.setCrosswalks(JunctionMarkingSetting.OFF);
        center.setStopLines(JunctionMarkingSetting.OFF);
        var plain = com.plot.plugin.road.golden.RoadGoldenHarness.run(fixture).preview().aggregate();
        assertTrue(marked.surfaceOverlayAuthorizations.values().stream().anyMatch(auth ->
            auth.ownerId().equals("junction:" + center.getId())));
        assertEquals(plain.expectedRoadSurfaces, marked.expectedRoadSurfaces);
        assertEquals(plain.expectedTunnelCavity, marked.expectedTunnelCavity);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void asymmetricRailUsesBothLocalOffsetsRegardlessOfEdgeStorage(boolean reverse) {
        var network = new RoadNetwork();
        var junction = node(network, 0, 0);
        var leaf = network.createNode(new Vec2d(40, 0));
        var edge = reverse ? edge(network, leaf, junction) : edge(network, junction, leaf);
        var road = network.getRoad(edge.getRoadId());
        var style = com.plot.plugin.road.model.section.CenterLineStyle.RAIL;
        road.setLaneCount(2);
        road.setCenterLineStyle(style);
        var first = road.getCrossSection();
        first.getCarriageway().setLaneWidthAt(0, 2);
        first.getCarriageway().setLaneWidthAt(1, 6);
        first.getCarriageway().syncDerivedWidth(style, false, 0);
        var second = first.copy();
        second.getCarriageway().setLaneWidthAt(0, 6);
        second.getCarriageway().setLaneWidthAt(1, 2);
        second.getCarriageway().syncDerivedWidth(style, false, 0);
        road.setDesignEntryNodeId(junction.getId());
        road.setVariableCrossSections(new com.plot.plugin.road.model.section.RoadVariableCrossSections(
            List.of(com.plot.plugin.road.model.section.StationCrossSection.at(4, second)),
            com.plot.plugin.road.model.section.VariableCrossSectionTransitionMode.STEP));
        var blocks = new JunctionBlocks();
        markings.generateElevatedRailwayContinuation(blocks, junction, network, List.of(edge), 72);
        var rails = blocks.getSolids().primitives().stream().filter(primitive ->
            com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver.isRailBlockId(primitive.materialId()))
            .map(primitive -> generator.toBlockPos(primitive.planPoint(), primitive.elevation())).toList();
        assertTrue(rails.stream().anyMatch(pos -> pos.getX() == 1 && pos.getZ() == -2), () -> rails.toString());
        assertTrue(rails.stream().anyMatch(pos -> pos.getX() >= 5 && pos.getZ() == 2), () -> rails.toString());
    }

    @Test
    void productionGradeSeparatedRailKeepsItsTrackAboveTheLowerRoad() {
        var fixture = com.plot.plugin.road.golden.RoadGoldenScenarioFactory.r11GradeSeparated();
        var elevated = fixture.network().getRoad("ns");
        elevated.setCenterLineStyle(com.plot.plugin.road.model.section.CenterLineStyle.RAIL);
        var result = com.plot.plugin.road.golden.RoadGoldenHarness.run(fixture).preview().aggregate();
        var tracks = result.placementRecords.entrySet().stream()
            .filter(entry -> com.plot.plugin.road.pipeline.marking.RoadRailShapeResolver.isRailBlockId(entry.getValue().newBlockId))
            .map(java.util.Map.Entry::getKey)
            .filter(pos -> Math.abs(pos.getX()) <= 2 && Math.abs(pos.getZ()) <= 2)
            .toList();
        assertFalse(tracks.isEmpty());
        for (var pos : tracks) {
            assertEquals(RoadSolidLayer.MARKING, result.placementLayers.get(pos));
            assertTrue(pos.getY() > 72);
            assertFalse(result.expectedTunnelCavity.contains(pos));
        }
        assertTrue(result.expectedRoadSurfaces.values().stream().anyMatch(surface ->
            surface.isCarriageway() && surface.position().equals(new BlockPos(0, 70, 0))));
    }

    @Test
    void productionTunnelJunctionKeepsMarkingsOutOfCavityAndNaturalCover() {
        var flat = com.plot.plugin.road.golden.RoadGoldenScenarioFactory.r04CrossJunction();
        var network = flat.network();
        network.getNodes().values().forEach(node -> node.setManualElevation(64.0));
        var junction = network.getNodes().values().stream().filter(node -> node.getDegree() >= 3)
            .findFirst().orElseThrow();
        junction.setCornerRadius(6.0);
        junction.setCrosswalks(JunctionMarkingSetting.ON);
        junction.setStopLines(JunctionMarkingSetting.ON);
        junction.setTurnArrows(JunctionMarkingSetting.ON);
        flat.config().setTerrainStyle(com.plot.plugin.road.terrain.RoadTerrainStyle.SMOOTH);
        com.plot.core.terrain.TerrainSampler mountain = new com.plot.core.terrain.TerrainSampler() {
            @Override
            public int sampleSurfaceY(Vec2d point) {
                return 90;
            }

            @Override
            public boolean isSolidBlock(int x, int y, int z) {
                return y <= 90;
            }
        };
        var fixture = new com.plot.plugin.road.golden.RoadGoldenScenario(
            "P2533-tunnel-junction", "marked tunnel junction", network, mountain, flat.config());
        var result = com.plot.plugin.road.golden.RoadGoldenHarness.run(fixture).preview().aggregate();
        assertFalse(result.expectedTunnelCavity.isEmpty());
        assertTrue(result.expectedTunnelCavity.stream().noneMatch(pos ->
            result.placementLayers.get(pos) == RoadSolidLayer.MARKING));
        assertTrue(result.placementRecords.values().stream().noneMatch(record -> record.pos.getY() >= 90
            && com.plot.plugin.road.pipeline.corridor.RoadPavementSupportMaterials.isAirId(record.newBlockId)));
        // JFA06: positive existence — facilities must actually place on owned pavement.
        var owned = result.surfaceOverlayAuthorizations.values().stream()
            .filter(auth -> auth.ownerId().equals("junction:" + junction.getId()))
            .map(auth -> auth.position())
            .toList();
        assertFalse(owned.isEmpty(), "tunnel junction must emit stop/crosswalk/arrow overlays");
        for (var pos : owned) {
            assertEquals(RoadSolidLayer.MARKING, result.placementLayers.get(pos));
            assertNotNull(result.expectedRoadSurfaces.get(pos));
            assertFalse(result.expectedTunnelCavity.contains(pos));
        }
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

    private Set<BlockPos> voxels(JunctionBlocks blocks) {
        return blocks.getSolids().primitives().stream().filter(p -> p.layer() == RoadSolidLayer.MARKING)
            .map(p -> generator.toBlockPos(p.planPoint(), p.elevation())).collect(Collectors.toSet());
    }
}
