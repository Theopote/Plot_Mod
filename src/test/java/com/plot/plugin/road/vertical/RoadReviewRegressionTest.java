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
        for (String json : List.of("{'nodes':[null]}", "{'nodes':[{}]}",
                "{'nodes':[{'id':'a'},{'id':'a'}]}", "{'edges':[{'id':'e','startNodeId':'x','endNodeId':'y'}]}")) {
            assertThrows(RoadNetworkFormatException.class, () -> RoadNetwork.fromJson(json.replace("'", "\"")));
        }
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
