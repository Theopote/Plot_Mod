package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.core.command.BlockRecord;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.golden.RoadGoldenHarness;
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
        assertFalse(voxels(blocks).isEmpty());
        assertEquals(Set.copyOf(voxels(blocks)).size(), voxels(blocks).size());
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
        var tracks = result.placementRecords.entrySet().stream()
            .filter(entry -> RoadRailShapeResolver.isRailBlockId(entry.getValue().newBlockId))
            .map(java.util.Map.Entry::getKey)
            .toList();
        assertFalse(tracks.isEmpty(), "elevated rail must place");
        int seated = 0;
        for (var pos : tracks) {
            assertEquals(RoadSolidLayer.MARKING, result.placementLayers.get(pos));
            var below = pos.down();
            var supportLayer = result.placementLayers.get(below);
            var support = result.expectedRoadSurfaces.get(below);
            if (support != null && support.isCarriageway()
                    && (supportLayer == RoadSolidLayer.ROAD
                    || supportLayer == RoadSolidLayer.BRIDGE
                    || supportLayer == RoadSolidLayer.MARKING)) {
                seated++;
                assertTrue(pos.getY() >= 71, "elevated rail must stay above lower grade at " + pos);
            }
        }
        assertTrue(seated > 0, "at least some rails must sit on evidenced upper pavement");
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
        return blocks.getSolids().primitives().stream()
            .filter(p -> p.layer() == RoadSolidLayer.MARKING)
            .map(p -> generator.toBlockPos(p.planPoint(), p.elevation()))
            .collect(Collectors.toSet());
    }

    private List<BlockPos> railVoxels(JunctionBlocks blocks) {
        return blocks.getSolids().primitives().stream()
            .filter(p -> RoadRailShapeResolver.isRailBlockId(p.materialId()))
            .map(p -> generator.toBlockPos(p.planPoint(), p.elevation()))
            .toList();
    }
}
