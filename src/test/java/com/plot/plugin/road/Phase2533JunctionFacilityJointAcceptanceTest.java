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
