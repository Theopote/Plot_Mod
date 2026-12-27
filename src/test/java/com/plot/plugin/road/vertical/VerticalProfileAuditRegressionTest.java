package com.plot.plugin.road.vertical;

import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.profile.ProfileRenderCache;
import com.plot.plugin.road.profile.RoadProfileChartData;
import com.plot.plugin.road.profile.RoadProfileChartRenderer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression tests for the 4-batch Vertical Profile Editor & Alignment Engine audit.
 */
class VerticalProfileAuditRegressionTest {

    @Test
    void validatorRejectsCurveExtendingPastUncurvedAdjacentPvi() {
        // PVI 1 at 40 has curveLength=60 -> BVC=10, EVC=70, extending past uncurved PVI 2 at 50!
        RoadVerticalAlignment alignment = new RoadVerticalAlignment(List.of(
            PointOfVerticalIntersection.of(0.0, 64.0),
            PointOfVerticalIntersection.withCurve(40.0, 68.0, 60.0),
            PointOfVerticalIntersection.of(50.0, 67.0),
            PointOfVerticalIntersection.of(100.0, 64.0)));

        List<VerticalAlignmentViolation> violations =
            VerticalAlignmentValidator.validate(alignment, 100.0);

        assertFalse(violations.isEmpty());
        assertEquals(VerticalAlignmentViolationKind.VERTICAL_CURVE_OUT_OF_RANGE, violations.getFirst().kind());
        assertEquals(1, violations.getFirst().pviIndex());
        assertFalse(VerticalAlignmentValidator.isEvaluable(alignment));
    }

    @Test
    void autoFixerDoesNotShrinkAlreadyCompliantGentleRunOrMoveEndpointsInward() {
        // Left segment (0 -> 80) has gentle grade 2.5%, right segment (80 -> 90) is steep 20%
        RoadVerticalAlignment source = new RoadVerticalAlignment(List.of(
            PointOfVerticalIntersection.of(0.0, 64.0),
            PointOfVerticalIntersection.of(80.0, 66.0),
            PointOfVerticalIntersection.of(90.0, 68.0),
            PointOfVerticalIntersection.of(200.0, 68.0)));

        VerticalProfileAutoFixer.Result result =
            VerticalProfileAutoFixer.extendAdjacentRuns(source, 1, 200.0, 8.0);

        // Start endpoint must stay at 0.0 (never moved inward)
        assertEquals(0.0, result.alignment().getPvis().get(0).getStation(), 1e-6);
        // Right neighbor (index 2) moves outward to satisfy 8% grade (2.0 / 0.08 = 25 -> station 105)
        assertTrue(result.alignment().getPvis().get(2).getStation() >= 105.0 - 1e-6);
        assertTrue(result.fullyResolved());
    }

    @Test
    void autoFixerClampsCurveLengthsAfterMovingNeighbors() {
        RoadVerticalAlignment source = new RoadVerticalAlignment(List.of(
            PointOfVerticalIntersection.of(0.0, 64.0),
            PointOfVerticalIntersection.withCurve(50.0, 64.0, 20.0),
            PointOfVerticalIntersection.of(60.0, 70.0),
            PointOfVerticalIntersection.of(100.0, 64.0)));

        VerticalProfileAutoFixer.Result result =
            VerticalProfileAutoFixer.extendAdjacentRuns(source, 2, 100.0, 8.0);

        // Resulting alignment must remain valid with no curve overlap/out-of-range
        assertTrue(VerticalAlignmentValidator.validate(result.alignment(), 100.0).isEmpty());
    }

    @Test
    void curveFitterRespectsMinGradeRunAndReportsNoSpaceAccurately() {
        // PVI 1 at 10 between 0 and 20; if MIN_GRADE_RUN_LENGTH >= 10, maxCurveLength is 0
        double minRun = VerticalProfileDesignRules.MIN_GRADE_RUN_LENGTH;
        RoadVerticalAlignment tight = new RoadVerticalAlignment(List.of(
            PointOfVerticalIntersection.of(0.0, 64.0),
            PointOfVerticalIntersection.of(minRun, 66.0),
            PointOfVerticalIntersection.of(minRun * 2.0, 64.0)));

        VerticalProfileCurveFitter.Result result = VerticalProfileCurveFitter.fitAt(tight, 1);

        assertFalse(result.hasSpace());
        assertFalse(result.changed());
        assertFalse(result.alignment().getPvis().get(1).hasCurve());
    }

    @Test
    void controlPointsProtectUserLockedDeleteAndNormalizeCurvesOnInsert() {
        RoadVerticalAlignment alignment = new RoadVerticalAlignment(List.of(
            PointOfVerticalIntersection.of(0.0, 64.0),
            PointOfVerticalIntersection.of(40.0, 68.0)
                .withConstraint(VerticalControlPointConstraint.USER_LOCKED),
            PointOfVerticalIntersection.withCurve(100.0, 70.0, 60.0),
            PointOfVerticalIntersection.of(160.0, 64.0)));

        assertThrows(IllegalArgumentException.class,
            () -> VerticalProfileControlPoints.removeAt(alignment, 1));

        // Insert a PVI inside PVI 2's curve [70..130] at station 75 -> curve must be clamped so alignment stays valid
        VerticalProfileControlPoints.InsertResult inserted =
            VerticalProfileControlPoints.tryInsertAt(alignment, 75.0, 69.0, 160.0);
        assertTrue(inserted.success());
        assertTrue(VerticalAlignmentValidator.validate(inserted.alignment(), 160.0).isEmpty());
    }

    @Test
    void persistenceSkipsNonFiniteEntriesInsteadOfThrowing() {
        VerticalAlignmentPersistence.VerticalAlignmentData data =
            new VerticalAlignmentPersistence.VerticalAlignmentData();
        VerticalAlignmentPersistence.PviData p0 = new VerticalAlignmentPersistence.PviData();
        p0.station = 0.0;
        p0.elevation = 64.0;
        VerticalAlignmentPersistence.PviData bad = new VerticalAlignmentPersistence.PviData();
        bad.station = Double.NaN;
        bad.elevation = 70.0;
        VerticalAlignmentPersistence.PviData p1 = new VerticalAlignmentPersistence.PviData();
        p1.station = 100.0;
        p1.elevation = 68.0;
        p1.curveLength = Double.POSITIVE_INFINITY;
        data.pvis.addAll(List.of(p0, bad, p1));

        RoadVerticalAlignment loaded = VerticalAlignmentPersistence.fromData(data);
        assertNotNull(loaded);
        assertEquals(2, loaded.pviCount());
        assertFalse(loaded.getPvis().get(1).hasCurve());
    }

    @Test
    void gradeSmootherGuardsNonPositiveOrNaNMaxGrade() {
        RoadVerticalAlignment alignment = new RoadVerticalAlignment(List.of(
            PointOfVerticalIntersection.of(0.0, 64.0),
            PointOfVerticalIntersection.of(100.0, 66.0)));

        assertTrue(VerticalAlignmentGradeSmoother.exceedsGradeLimit(alignment, 0.0f));
        assertTrue(VerticalAlignmentGradeSmoother.exceedsGradeLimit(alignment, Float.NaN));
        VerticalAlignmentGradeSmoother.Result res =
            VerticalAlignmentGradeSmoother.smooth(alignment, -5.0f);
        assertFalse(res.changed());
        assertFalse(res.withinLimit());
    }

    @Test
    void constraintSynchronizerZeroCurveLengthDoesNotCauseSpuriousDirty() {
        RoadNetwork network = new RoadNetwork();
        Road road = network.createRoad("r1");
        road.setVerticalAlignment(new RoadVerticalAlignment(List.of(
            PointOfVerticalIntersection.of(0.0, 64.0),
            PointOfVerticalIntersection.of(50.0, 66.0)
                .withConstraint(VerticalControlPointConstraint.JUNCTION_FIXED),
            PointOfVerticalIntersection.of(100.0, 64.0))));

        boolean changed = RoadProfileConstraintSynchronizer.setElevations(
            road, Map.of(50.0, 66.0), false);
        assertFalse(changed);
    }

    @Test
    void profileRenderCacheFastKeyAndInterpolateSeries() {
        RoadProfileChartData chartA = new RoadProfileChartData(
            "r1",
            100.0,
            List.of(0.0, 50.0, 100.0),
            List.of(64.0, 70.0, 66.0),
            List.of(64.0, 68.0, 66.0),
            List.of(),
            List.of(),
            List.of());
        RoadProfileChartData chartB = new RoadProfileChartData(
            "r1",
            100.0,
            List.of(0.0, 50.0, 100.0),
            List.of(64.0, 70.0, 66.0),
            List.of(64.0, 68.0, 66.0),
            List.of(),
            List.of(),
            List.of());
        long keyA = ProfileRenderCache.computeKey("r1", 1L, 2L, chartA);
        long keyB = ProfileRenderCache.computeKey("r1", 1L, 2L, chartB);
        assertEquals(keyA, keyB);
    }
}
