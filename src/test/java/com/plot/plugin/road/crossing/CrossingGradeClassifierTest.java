package com.plot.plugin.road.crossing;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.vertical.PointOfVerticalIntersection;
import com.plot.plugin.road.vertical.RoadVerticalAlignment;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrossingGradeClassifierTest {

    private static final com.plot.plugin.config.RoadSystemConfig CONFIG =
        new com.plot.plugin.config.RoadSystemConfig("test");

    @Test
    void missingProfilesStayAtGrade() {
        RoadNetwork network = twoRoads();
        RoadCrossing crossing = CrossingGradeClassifier.classifyTwoRoad(
            network, "a", 5.0, "b", 5.0, new Vec2d(5, 5), CONFIG);
        assertEquals(CrossingType.AT_GRADE, crossing.type());
        assertNull(crossing.elevatedRoadId());
    }

    @Test
    void smallElevationGapStaysAtGrade() {
        RoadNetwork network = twoRoads();
        setFlatProfile(network, "a", 64.0);
        setFlatProfile(network, "b", 65.0);
        RoadCrossing crossing = CrossingGradeClassifier.classifyTwoRoad(
            network, "a", 5.0, "b", 5.0, new Vec2d(5, 5), CONFIG);
        assertEquals(CrossingType.AT_GRADE, crossing.type());
    }

    @Test
    void profileSuggestsGradeSeparationMatchesClassifierThreshold() {
        RoadNetwork network = twoRoads();
        setFlatProfile(network, "a", 64.0);
        setFlatProfile(network, "b", 72.0);
        assertTrue(CrossingGradeClassifier.profileSuggestsGradeSeparation(network, "a", 5.0, "b", 5.0, CONFIG));
        setFlatProfile(network, "b", 65.0);
        assertFalse(CrossingGradeClassifier.profileSuggestsGradeSeparation(network, "a", 5.0, "b", 5.0, CONFIG));
    }

    @Test
    void clearanceGapMarksGradeSeparatedWithHigherRoadElevated() {
        RoadNetwork network = twoRoads();
        setFlatProfile(network, "a", 64.0);
        setFlatProfile(network, "b", 72.0);
        RoadCrossing crossing = CrossingGradeClassifier.classifyTwoRoad(
            network, "a", 5.0, "b", 5.0, new Vec2d(5, 5), CONFIG);
        assertEquals(CrossingType.GRADE_SEPARATED, crossing.type());
        assertEquals("b", crossing.elevatedRoadId());
        assertEquals(8.0, crossing.crossingClearance(), 1e-9);
    }

    @Test
    void stackWithStackedProfilesMarksGradeSeparated() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("loop");
        road.setVerticalAlignment(new RoadVerticalAlignment(java.util.List.of(
            PointOfVerticalIntersection.of(0.0, 64.0),
            PointOfVerticalIntersection.of(10.0, 64.0),
            PointOfVerticalIntersection.of(20.0, 72.0),
            PointOfVerticalIntersection.of(30.0, 72.0))));
        RoadStackCrossing stack = CrossingGradeClassifier.classifyStack(
            network, road.getId(), 5.0, 25.0, new Vec2d(5, 5), CONFIG);
        assertEquals(CrossingType.GRADE_SEPARATED, stack.type());
        assertEquals(5.0, stack.resolvedLowerStation(), 1e-9);
        assertEquals(25.0, stack.resolvedUpperStation(), 1e-9);
    }

    @Test
    void skewSlopedCrossingEdgeClearanceDetectsCornerCollision() {
        // Two 10-block wide roads crossing at a shallow skew angle (~15 deg, sin ~ 0.259):
        // Center separation at (50, 50) is 7.0 (>= 6.0), but opposing 15% grades drop edge separation below 6.0.
        RoadNetwork network = new RoadNetwork();
        Road a = network.createRoad("a");
        Road b = network.createRoad("b");
        a.setWidth(10);
        b.setWidth(10);
        var a1 = network.createNode(new Vec2d(0, 0));
        var a2 = network.createNode(new Vec2d(100, 0));
        network.createEdge(a1.getId(), a2.getId(), java.util.List.of(a1.getPosition(), a2.getPosition()), "a");
        double cos = Math.cos(Math.toRadians(15.0));
        double sin = Math.sin(Math.toRadians(15.0));
        var b1 = network.createNode(new Vec2d(50 - 50 * cos, -50 * sin));
        var b2 = network.createNode(new Vec2d(50 + 50 * cos, 50 * sin));
        network.createEdge(b1.getId(), b2.getId(), java.util.List.of(b1.getPosition(), b2.getPosition()), "b");

        // Road A rises from 56.5 -> 71.5 (+15% grade, 64.0 at station 50)
        a.setVerticalAlignment(new RoadVerticalAlignment(java.util.List.of(
            PointOfVerticalIntersection.of(0.0, 56.5),
            PointOfVerticalIntersection.of(100.0, 71.5))));
        // Road B drops from 78.5 -> 63.5 (-15% grade, 71.0 at station 50 => center diff = 7.0)
        b.setVerticalAlignment(new RoadVerticalAlignment(java.util.List.of(
            PointOfVerticalIntersection.of(0.0, 78.5),
            PointOfVerticalIntersection.of(100.0, 63.5))));

        var config = new com.plot.plugin.config.RoadSystemConfig("test");
        double edgeSep = CrossingGradeClassifier.minimumOverlapSeparation(network, "a", 50.0, "b", 50.0, false);
        assertTrue(edgeSep < 6.0, "Expected skew overlap edge separation < 6.0, got " + edgeSep);
        assertFalse(CrossingGradeClassifier.profileSuggestsGradeSeparation(network, "a", 50.0, "b", 50.0, config));
        RoadCrossing crossing = CrossingGradeClassifier.classifyTwoRoad(
            network, "a", 50.0, "b", 50.0, new Vec2d(50, 0), config);
        assertEquals(CrossingType.AT_GRADE, crossing.type());
    }

    private static RoadNetwork twoRoads() {
        RoadNetwork network = new RoadNetwork();
        network.createRoad("a");
        network.createRoad("b");
        return network;
    }

    private static void setFlatProfile(RoadNetwork network, String roadId, double elevation) {
        network.getRoad(roadId).setVerticalAlignment(new RoadVerticalAlignment(java.util.List.of(
            PointOfVerticalIntersection.of(0.0, elevation),
            PointOfVerticalIntersection.of(10.0, elevation))));
    }
}
