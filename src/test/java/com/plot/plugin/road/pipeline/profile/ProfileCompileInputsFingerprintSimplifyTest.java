package com.plot.plugin.road.pipeline.profile;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfileCompileInputsFingerprintSimplifyTest {

    @Test
    void simplifyCollinearDropsSameDirectionDensifyVertices() {
        List<Vec2d> densified = List.of(
            new Vec2d(0, 0),
            new Vec2d(5, 0),
            new Vec2d(10, 0),
            new Vec2d(15, 0));
        List<Vec2d> simplified = ProfileCompileInputsFingerprint.simplifyCollinear(densified);
        assertEquals(2, simplified.size());
        assertEquals(0.0, simplified.getFirst().x, 1e-9);
        assertEquals(15.0, simplified.getLast().x, 1e-9);
    }

    @Test
    void simplifyCollinearKeepsOneHundredEightyDegreeTurnBack() {
        List<Vec2d> turnBack = List.of(
            new Vec2d(0, 0),
            new Vec2d(15, 0),
            new Vec2d(10, 0));
        List<Vec2d> simplified = ProfileCompileInputsFingerprint.simplifyCollinear(turnBack);
        assertEquals(3, simplified.size(), "turn-back apex must be retained");
        assertEquals(15.0, simplified.get(1).x, 1e-9);
    }

    @Test
    void equalLengthOppositeShapesProduceDistinctGeometryHashes() {
        RoadNetwork networkA = polylineRoad("a", List.of(
            new Vec2d(0, 0), new Vec2d(15, 0), new Vec2d(10, 0)));
        RoadNetwork networkB = polylineRoad("b", List.of(
            new Vec2d(0, 0), new Vec2d(-5, 0), new Vec2d(10, 0)));
        int hashA = ProfileCompileInputsFingerprint.geometryHash(networkA, networkA.getRoad("a"));
        int hashB = ProfileCompileInputsFingerprint.geometryHash(networkB, networkB.getRoad("b"));
        assertNotEquals(hashA, hashB);
        assertTrue(hashA != 0 || hashB != 0);
    }

    @Test
    void fingerprintChangesWhenFlatOverridesNodeLocksWidthOrSlopeOverridesChange() {
        RoadNetwork network = polylineRoad("r1", List.of(new Vec2d(0, 0), new Vec2d(50, 0)));
        Road road = network.getRoad("r1");
        var config = new com.plot.plugin.config.RoadSystemConfig("test");
        var bounds = com.plot.plugin.road.vertical.RoadWorldElevationBounds.fallback();

        var base = ProfileCompileInputsFingerprint.of(
            network, road, null, List.of(), null, bounds, 1L, config, null);

        // 1) Flat intersection override
        var intent = new com.plot.plugin.road.vertical.FlatVerticalIntent(64.0);
        road.setFlatVerticalIntent(intent);
        var withIntent = ProfileCompileInputsFingerprint.of(
            network, road, null, List.of(), null, bounds, 1L, config, null);
        intent.setIntersectionOverride("n1", 70.0);
        var withOverride = ProfileCompileInputsFingerprint.of(
            network, road, null, List.of(), null, bounds, 1L, config, null);
        org.junit.jupiter.api.Assertions.assertNotEquals(withIntent, withOverride);

        // 2) Node manual elevation
        RoadNode startNode = network.getNodes().values().iterator().next();
        startNode.setManualElevation(72.0, com.plot.plugin.road.model.ManualElevationOrigin.USER_LOCKED);
        var withNodeLock = ProfileCompileInputsFingerprint.of(
            network, road, null, List.of(), null, bounds, 1L, config, null);
        org.junit.jupiter.api.Assertions.assertNotEquals(withOverride, withNodeLock);

        // 3) Road width
        road.setWidth(11);
        var withWidth = ProfileCompileInputsFingerprint.of(
            network, road, null, List.of(), null, bounds, 1L, config, null);
        org.junit.jupiter.api.Assertions.assertNotEquals(withNodeLock, withWidth);

        // 4) Edge slope overrides
        var edge = network.getEdges().values().iterator().next();
        edge.setSlopeOverrides(List.of(new com.plot.plugin.road.model.RoadEdge.SlopeOverride(0.0, 20.0, 4.0f)));
        var withSlopeOv = ProfileCompileInputsFingerprint.of(
            network, road, null, List.of(), null, bounds, 1L, config, null);
        org.junit.jupiter.api.Assertions.assertNotEquals(withWidth, withSlopeOv);
        org.junit.jupiter.api.Assertions.assertNotEquals(base, withSlopeOv);
    }

    private static RoadNetwork polylineRoad(String roadId, List<Vec2d> points) {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad(roadId);
        RoadNode start = network.createNode(points.getFirst().copy());
        RoadNode end = network.createNode(points.getLast().copy());
        network.createEdge(start.getId(), end.getId(), points, road.getId());
        return network;
    }
}
