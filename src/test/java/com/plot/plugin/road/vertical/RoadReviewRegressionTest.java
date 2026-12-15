package com.plot.plugin.road.vertical;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.RoadConstructionType;
import com.plot.plugin.road.RoadGeometryUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNetworkFormatException;
import com.plot.plugin.road.station.RoadStationMirroring;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RoadReviewRegressionTest {
    @Test
    void invalidNetworkRecordsProduceFormatErrors() {
        assertThrows(RoadNetworkFormatException.class, () -> RoadNetwork.fromJson("{}"));
        for (String nodes : List.of("[null]", "[{}]", "[{'id':'a'}]",
                "[{'id':'a','position':{'x':0}}]",
                "[{'id':'a','position':{'x':0,'y':1}},{'id':'a','position':{'x':1,'y':2}}]")) {
            String json = "{'schemaVersion':4,'edges':[],'roads':[],'nodes':" + nodes + "}";
            assertThrows(RoadNetworkFormatException.class, () -> RoadNetwork.fromJson(json.replace("'", "\"")));
        }
        String orphan = """
            {"schemaVersion":4,"nodes":[],"roads":[],"edges":[{"id":"e","startNodeId":"x",
            "endNodeId":"y","centerlinePoints":[{"x":0,"y":0},{"x":1,"y":1}]}]}
            """;
        assertThrows(RoadNetworkFormatException.class, () -> RoadNetwork.fromJson(orphan));
    }

    @Test
    void compiledProfileTracksEditsAndRejectsNonFiniteStations() {
        var alignment = new RoadVerticalAlignment(List.of(
            new PointOfVerticalIntersection(0, 60), new PointOfVerticalIntersection(10, 61)));
        assertTrue(VerticalAlignmentGeometry.gradeAt(alignment, Double.NaN).isEmpty());
        assertTrue(VerticalAlignmentGeometry.elevationAt(alignment, Double.NaN).isEmpty());
        assertEquals(60.5, VerticalAlignmentGeometry.elevationAt(alignment, 5).orElseThrow());
        var index = alignment.profileIndex();
        assertEquals(10, VerticalAlignmentGeometry.gradeAt(alignment, 5).orElseThrow());
        assertSame(index, alignment.profileIndex());
        alignment.addPvi(new PointOfVerticalIntersection(20, 59));
        assertEquals(10, VerticalAlignmentGeometry.gradeAt(alignment, 10).orElseThrow());
        assertEquals(-20, VerticalAlignmentGeometry.gradeAt(alignment, 15).orElseThrow());
        assertNotSame(index, alignment.profileIndex());
        alignment.clearPvis();
        assertTrue(VerticalAlignmentGeometry.elevationAt(alignment, 5).isEmpty());
    }

    @Test
    void crossingRadiusUsesNodeLimits() {
        var crossing = com.plot.plugin.road.crossing.RoadCrossing.atGrade(
            "a", 1, "b", 2, new Vec2d(1, 2));
        assertEquals(com.plot.plugin.road.model.RoadNode.MAX_CORNER_RADIUS,
            crossing.withCornerRadius(1e20).cornerRadius());
        assertNull(crossing.withCornerRadius(Double.NaN).cornerRadius());
    }

    @Test
    void shortSteepRunBetweenSamplesIsDetected() {
        var alignment = new RoadVerticalAlignment(List.of(
            new PointOfVerticalIntersection(0, 60), new PointOfVerticalIntersection(1, 60),
            new PointOfVerticalIntersection(2, 61), new PointOfVerticalIntersection(10, 61)));
        assertTrue(VerticalAlignmentGradeSmoother.exceedsGradeLimit(alignment, 8));
    }

    @Test
    void overlappingCurvesCannotBeEvaluated() {
        var alignment = new RoadVerticalAlignment(List.of(
            new PointOfVerticalIntersection(0, 60), new PointOfVerticalIntersection(10, 60, 8.0),
            new PointOfVerticalIntersection(12, 61, 8.0), new PointOfVerticalIntersection(25, 61)));
        assertTrue(VerticalAlignmentGeometry.elevationAt(alignment, 11).isEmpty());
        assertTrue(VerticalAlignmentGeometry.gradeAt(alignment, 11).isEmpty());
    }

    @Test
    void reversingPartOfAlignmentKeepsStationsOrdered() {
        var alignment = new RoadVerticalAlignment(List.of(
            new PointOfVerticalIntersection(10, 60), new PointOfVerticalIntersection(20, 61),
            new PointOfVerticalIntersection(30, 62), new PointOfVerticalIntersection(40, 63)));
        var result = RoadStationMirroring.mirrorVerticalAlignmentInRange(alignment, 15, 35);
        assertTrue(VerticalAlignmentGeometry.isEvaluable(result));
        assertEquals(62, result.getPvis().get(1).getElevation());
    }

    @Test
    void fractionalDistanceAndNegativeFill() {
        assertEquals(1.5, FlatElevationConstructionMetrics.accumulateSegment(
            RoadConstructionType.CUT, -3, 0.5).cutVolume());
        assertEquals(0, FlatElevationConstructionMetrics.accumulateSegment(
            RoadConstructionType.FILL, -3, 0.5).fillVolume());
    }

    @Test
    void oversizedCanvasFailsBeforeScanning() {
        assertThrows(IllegalArgumentException.class, () -> RoadGeometryUtils.collectWorldCellPlanPoints(
            List.of(new Vec2d(0, 0), new Vec2d(100000, 0), new Vec2d(0, 100000)), null));
    }
}
