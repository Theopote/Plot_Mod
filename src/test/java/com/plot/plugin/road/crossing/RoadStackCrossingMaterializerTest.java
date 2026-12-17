package com.plot.plugin.road.crossing;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadStackCrossingMaterializerTest {

    @Test
    void materializesFourArmJunctionAtSelfIntersection() {
        RoadNetwork network = figureEightNetwork();
        RoadStackCrossingReconciler.reconcileStackCrossings(network);
        RoadStackCrossing stack = network.getStackCrossings().values().iterator().next();

        RoadNetwork materialized = RoadCrossingMaterializer.materializeForSnapshot(network);

        RoadNode junction = materialized.getNodes().values().stream()
            .filter(node -> node.getDegree() >= 3)
            .findFirst()
            .orElseThrow();
        assertTrue(junction.getPosition().distance(new Vec2d(5, 5)) < 0.5);
        assertEquals(4, junction.getDegree());
        assertEquals(4, materialized.getEdges().size());
        assertTrue(materialized.getEdges().values().stream()
            .allMatch(edge -> stack.roadId().equals(edge.getRoadId())));
    }

    @Test
    void gradeSeparatedStackCrossingAssignsUpperAndLowerArms() {
        RoadNetwork network = figureEightNetwork();
        RoadStackCrossingReconciler.reconcileStackCrossings(network);
        RoadStackCrossing stack = network.getStackCrossings().values().iterator().next();
        network.setStackCrossingGradeSeparation(
            stack.id(),
            CrossingType.GRADE_SEPARATED,
            stack.stationA(),
            stack.stationB(),
            3.0);

        RoadNetwork materialized = RoadCrossingMaterializer.materializeForSnapshot(network);
        RoadNode junction = materialized.getNodes().values().stream()
            .filter(node -> node.getDegree() >= 3)
            .findFirst()
            .orElseThrow();

        assertTrue(junction.isStackGradeSeparated());
        assertEquals(2, junction.getStackLowerEdgeIds().size());
        assertEquals(2, junction.getStackUpperEdgeIds().size());
    }

    @Test
    void multiStackGradeSeparatedSpiralPreservesStationingAndEditedProfile() {
        RoadNetwork network = new RoadNetwork();
        var road = network.createRoad("spiral");
        var n1 = network.createNode(new Vec2d(0, 0));
        var n2 = network.createNode(new Vec2d(20, 0));
        // 螺旋双自交折线：在 (5,5) 与 (15,5) 处形成 2 处自交
        network.createEdge(
            n1.getId(),
            n2.getId(),
            List.of(
                new Vec2d(0, 0),
                new Vec2d(10, 10),
                new Vec2d(0, 10),
                new Vec2d(10, 0),
                new Vec2d(20, 10),
                new Vec2d(10, 10),
                new Vec2d(20, 0)),
            road.getId());
        RoadStackCrossingReconciler.reconcileStackCrossings(network);
        assertTrue(network.getStackCrossings().size() >= 2, "expected at least 2 self-intersections");
        for (RoadStackCrossing stack : List.copyOf(network.getStackCrossings().values())) {
            network.setStackCrossingGradeSeparation(
                stack.id(),
                CrossingType.GRADE_SEPARATED,
                stack.stationA(),
                stack.stationB(),
                6.0);
        }
        double totalLength = com.plot.plugin.road.station.RoadStationing.canonicalLength(network, road);
        var va = new com.plot.plugin.road.vertical.RoadVerticalAlignment(List.of(
            new com.plot.plugin.road.vertical.PointOfVerticalIntersection(0.0, 80.0),
            new com.plot.plugin.road.vertical.PointOfVerticalIntersection(totalLength, 140.0)));
        road.setVerticalAlignment(va);
        road.setProfileSource(com.plot.plugin.road.vertical.ProfileSource.EDITED);
        road.setEditedGeometrySignature(
            com.plot.plugin.road.vertical.EditedProfileGeometry.signature(network, road));

        var result = RoadCrossingMaterializer.materializeForSnapshotWithReport(network);
        RoadNetwork materialized = result.network();
        var matRoad = materialized.getRoad(road.getId());

        assertTrue(result.report().failures().isEmpty(),
            "all multi-stack grade-separated crossings must materialize cleanly: " + result.report().failures());
        assertTrue(com.plot.plugin.road.station.RoadStationing.isStationable(materialized, matRoad),
            "materialized stack-crossing road must remain stationable");
        assertTrue(
            com.plot.plugin.road.vertical.ResolvedProfileAuthority.usesEditedProfileForGeneration(materialized, matRoad),
            "edited vertical profile must be preserved across multi-stack materialization");
        double afterLength = com.plot.plugin.road.station.RoadStationing.canonicalLength(materialized, matRoad);
        assertEquals(totalLength, afterLength, 1.0,
            "stationing walk through paired stack arms must preserve total road length");
    }

    private static RoadNetwork figureEightNetwork() {
        RoadNetwork network = new RoadNetwork();
        var road = network.createRoad("figure-eight");
        var n1 = network.createNode(new Vec2d(0, 0));
        var n2 = network.createNode(new Vec2d(10, 0));
        network.createEdge(
            n1.getId(),
            n2.getId(),
            List.of(
                new Vec2d(0, 0),
                new Vec2d(10, 10),
                new Vec2d(0, 10),
                new Vec2d(10, 0)),
            road.getId());
        return network;
    }
}
