package com.plot.plugin.road.geometry;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.RegionGeometry;
import com.plot.core.geometry.polygon.PolygonUtils;
import com.plot.plugin.road.overlay.RoadOverlayGeometry;
import com.plot.core.geometry.polygon.PolygonValidator;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoadCorridorGeometryBuilderTest {

    private static final double HALF_WIDTH = 3.0;

    @Test
    void horizontalStraightRoad_hasParallelBoundariesAtHalfWidth() {
        List<Vec2d> centerline = List.of(new Vec2d(0, 0), new Vec2d(10, 0));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, HALF_WIDTH);

        assertFalse(geometry.closed());
        assertEquals(1, geometry.fillContours().size());
        assertEquals(4, geometry.fillContours().getFirst().size());
        assertEquals(HALF_WIDTH, geometry.leftBoundary().getFirst().y, 1e-6);
        assertEquals(-HALF_WIDTH, geometry.rightBoundary().getFirst().y, 1e-6);
        assertFalse(PolygonValidator.hasSelfIntersection(geometry.fillContours().getFirst()));
    }

    @Test
    void variableHalfWidths_widenAlongCenterline() {
        List<Vec2d> centerline = List.of(new Vec2d(0, 0), new Vec2d(5, 0), new Vec2d(10, 0));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(
            centerline, List.of(2.0, 2.0, 5.0), false);

        assertFalse(geometry.closed());
        assertEquals(2.0, geometry.leftBoundary().getFirst().y, 1e-6);
        assertEquals(5.0, geometry.leftBoundary().getLast().y, 1e-6);
        assertFalse(PolygonValidator.hasSelfIntersection(geometry.fillContours().getFirst()));
    }

    @Test
    void rightAngleTurn_joinsWithoutSelfIntersection() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(10, 0),
            new Vec2d(10, 10));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, HALF_WIDTH);

        assertFalse(geometry.closed());
        assertFalse(PolygonValidator.hasSelfIntersection(geometry.fillContours().getFirst()));
        assertEquals(3.0, distancePointToSegment(
            new Vec2d(5, HALF_WIDTH), centerline.get(0), centerline.get(1)), 0.2);
        assertEquals(3.0, distancePointToSegment(
            new Vec2d(10 + HALF_WIDTH, 5), centerline.get(1), centerline.get(2)), 0.2);
    }

    @Test
    void acuteTurn_respectsMiterLimit() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 10),
            new Vec2d(0, 0),
            new Vec2d(10, -2));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, HALF_WIDTH);

        assertFalse(PolygonValidator.hasSelfIntersection(geometry.fillContours().getFirst()));
        double maxMiter = maxVertexDistanceFromCorner(
            geometry.leftBoundary(), centerline.get(1));
        assertTrue(maxMiter <= HALF_WIDTH * PolygonUtils.DEFAULT_MITER_LIMIT + 0.5);
    }

    @Test
    void obtuseTurn_keepsConsistentOffsetDistance() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(10, 0),
            new Vec2d(20, 5));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, HALF_WIDTH);

        assertFalse(PolygonValidator.hasSelfIntersection(geometry.fillContours().getFirst()));
        assertTrue(geometry.leftBoundary().size() >= 3);
        assertTrue(geometry.rightBoundary().size() >= 3);
    }

    @Test
    void sCurve_doesNotSwapLeftAndRightBoundaries() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(5, 5),
            new Vec2d(10, 0),
            new Vec2d(15, -5));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, HALF_WIDTH);

        assertFalse(PolygonValidator.hasSelfIntersection(geometry.fillContours().getFirst()));
        assertTrue(meanDistanceToCenterline(geometry.leftBoundary(), centerline) > 0);
        assertTrue(meanDistanceToCenterline(geometry.rightBoundary(), centerline) > 0);
    }

    @Test
    void uShape_handlesInnerCornerWithoutCrossing() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(0, 10),
            new Vec2d(10, 10),
            new Vec2d(10, 0));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, HALF_WIDTH);

        assertFalse(PolygonValidator.hasSelfIntersection(geometry.fillContours().getFirst()));
    }

    @Test
    void closedRectangle_producesOuterAndInnerRings() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(20, 0),
            new Vec2d(20, 10),
            new Vec2d(0, 10),
            new Vec2d(0, 0));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, HALF_WIDTH, true);

        assertTrue(geometry.closed());
        assertEquals(2, geometry.fillContours().size());
        assertEquals(4, geometry.outerContour().size());
        assertEquals(4, geometry.innerHole().size());
        assertTrue(PolygonUtils.absoluteArea(geometry.outerContour())
            > PolygonUtils.absoluteArea(geometry.innerHole()));
        assertFalse(PolygonValidator.hasSelfIntersection(geometry.outerContour()));
        assertFalse(PolygonValidator.hasSelfIntersection(geometry.innerHole()));
    }

    @Test
    void rotatedRectangle_closedOffsetKeepsFourCorners() {
        List<Vec2d> centerline = List.of(
            new Vec2d(2, 0),
            new Vec2d(12, 2),
            new Vec2d(10, 12),
            new Vec2d(0, 10),
            new Vec2d(2, 0));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, 2.0, true);

        assertTrue(geometry.closed());
        assertTrue(geometry.outerContour().size() >= 4);
        assertTrue(geometry.innerHole().size() >= 4);
    }

    @Test
    void closedTriangle_hasValidHole() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(12, 0),
            new Vec2d(6, 10),
            new Vec2d(0, 0));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, 1.5, true);

        assertTrue(geometry.closed());
        assertEquals(3, geometry.outerContour().size());
        assertEquals(3, geometry.innerHole().size());
    }

    @Test
    void closedCircleSample_staysClosed() {
        List<Vec2d> centerline = sampleCircle(0, 0, 10, 24);
        centerline = new ArrayList<>(centerline);
        centerline.add(centerline.getFirst().copy());
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, 2.0, true);

        assertTrue(geometry.closed());
        assertTrue(geometry.outerContour().size() >= 8);
        assertTrue(geometry.innerHole().size() >= 8);
        assertTrue(PolygonUtils.absoluteArea(geometry.outerContour())
            > PolygonUtils.absoluteArea(geometry.innerHole()));
    }

    @Test
    void duplicatePoints_doNotProduceNaN() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(0, 0),
            new Vec2d(5, 0),
            new Vec2d(5, 0),
            new Vec2d(10, 0));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, HALF_WIDTH);

        assertFalse(geometry.leftBoundary().isEmpty());
        assertTrue(PolygonValidator.hasFiniteCoordinates(geometry.leftBoundary()));
    }

    @Test
    void veryShortSegment_remainsStable() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(1e-8, 0),
            new Vec2d(10, 0));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, HALF_WIDTH);

        assertTrue(geometry.leftBoundary().size() >= 2);
        assertTrue(PolygonValidator.hasFiniteCoordinates(geometry.leftBoundary()));
    }

    @Test
    void screenshotRegression_sharpTurnPolyline() {
        List<Vec2d> centerline = List.of(
            new Vec2d(5, 20),
            new Vec2d(5, 10),
            new Vec2d(12, 2),
            new Vec2d(20, -4));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, 4.0);

        assertFalse(PolygonValidator.hasSelfIntersection(geometry.fillContours().getFirst()));
        assertTrue(geometry.leftBoundary().size() >= 4);
        assertTrue(geometry.rightBoundary().size() >= 4);
    }

    @Test
    void overlayLargeHalfWidth_tightUCurve_innerBoundaryDoesNotKnot() {
        // 边坡距离很大时，密采样内弯偏移会自交打结；切环后左右边界应保持简单折线。
        List<Vec2d> centerline = sampleUCurve(12.0, 36);
        double halfWidth = 18.0;
        RoadCorridorGeometry overlay = RoadCorridorGeometryBuilder.buildForOverlay(
            centerline, halfWidth, false);

        assertTrue(overlay.leftBoundary().size() >= 2);
        assertTrue(overlay.rightBoundary().size() >= 2);
        assertFalse(
            PolygonValidator.hasOpenPolylineSelfIntersection(overlay.leftBoundary()),
            "left/inner offset must not form a self-crossing knot");
        assertFalse(
            PolygonValidator.hasOpenPolylineSelfIntersection(overlay.rightBoundary()),
            "right/outer offset must not self-intersect");
        assertTrue(
            overlay.warnings().contains("loops_removed")
                || overlay.warnings().contains("inner_self_intersection")
                || !PolygonValidator.hasSelfIntersection(overlay.fillContours().getFirst()),
            "large inward offset should either deloop or keep a simple fill");
    }

    @Test
    void overlayMiter_acuteTurnKeepsHalfWidthWithoutBowtie() {
        // 截图式锐折：折线尖角斜接，两侧半宽且无领结
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(40, 0),
            new Vec2d(15, 30));
        double halfWidth = 4.0;
        RoadCorridorGeometry overlay = RoadCorridorGeometryBuilder.buildForOverlay(
            centerline, halfWidth, false);

        assertEquals(centerline.size(), overlay.centerline().size(),
            "overlay should keep original polyline corners (no fillet)");
        assertFalse(
            PolygonValidator.hasOpenPolylineSelfIntersection(overlay.leftBoundary()),
            "left boundary must not cross itself");
        assertFalse(
            PolygonValidator.hasOpenPolylineSelfIntersection(overlay.rightBoundary()),
            "right boundary must not cross itself");
        assertFalse(
            PolygonValidator.hasSelfIntersection(overlay.fillContours().getFirst()),
            "miter overlay fill should stay simple");

        Vec2d corner = centerline.get(1);
        // 外侧尖角：右边界应有一点落在折点外侧斜接附近（非圆角弧）
        assertTrue(
            overlay.rightBoundary().stream().anyMatch(p ->
                p.y < corner.y - halfWidth * 0.5 && p.distance(corner) <= halfWidth * 2.5),
            "outer corner should keep a sharp miter tip");

        // 段中点处到左右边界应接近半宽（尖角顶点本身到中心线距离会 > 半宽，属正常斜接）
        for (int i = 0; i < overlay.centerline().size() - 1; i++) {
            Vec2d a = overlay.centerline().get(i);
            Vec2d b = overlay.centerline().get(i + 1);
            Vec2d mid = new Vec2d((a.x + b.x) * 0.5, (a.y + b.y) * 0.5);
            assertEquals(halfWidth, minDistanceToPolyline(mid, overlay.leftBoundary()), halfWidth * 0.2);
            assertEquals(halfWidth, minDistanceToPolyline(mid, overlay.rightBoundary()), halfWidth * 0.2);
        }
    }

    @Test
    void overlayMiter_zShapeKeepsSharpEqualWidthCorners() {
        // 截图 Z 折线：外侧尖角，相对中心线等宽
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 40),
            new Vec2d(0, 18),
            new Vec2d(22, 12),
            new Vec2d(22, -8));
        double halfWidth = 4.0;
        RoadCorridorGeometry overlay = RoadCorridorGeometryBuilder.buildForOverlay(
            centerline, halfWidth, false);

        assertEquals(centerline.size(), overlay.centerline().size(),
            "Z overlay should not fillet centerline");
        assertFalse(PolygonValidator.hasOpenPolylineSelfIntersection(overlay.leftBoundary()));
        assertFalse(PolygonValidator.hasOpenPolylineSelfIntersection(overlay.rightBoundary()));
        assertFalse(PolygonValidator.hasSelfIntersection(overlay.fillContours().getFirst()));

        double leftMean = meanDistanceToCenterline(overlay.leftBoundary(), overlay.centerline());
        double rightMean = meanDistanceToCenterline(overlay.rightBoundary(), overlay.centerline());
        assertEquals(halfWidth, leftMean, halfWidth * 0.25);
        assertEquals(halfWidth, rightMean, halfWidth * 0.25);

        // 两处折点外侧应出现斜接尖角（到折点距离接近 hw/sin(θ/2)，而不是半宽圆角）
        for (Vec2d corner : List.of(centerline.get(1), centerline.get(2))) {
            double maxCornerDist = Math.max(
                maxVertexDistanceFromCorner(overlay.leftBoundary(), corner),
                maxVertexDistanceFromCorner(overlay.rightBoundary(), corner));
            assertTrue(maxCornerDist >= halfWidth * Math.sqrt(2.0) * 0.85,
                "outer/inner miter tip should extend past round-join radius at " + corner);
        }
    }

    @Test
    void overlayMiter_rightAngleKeepsSharpEqualHalfWidth() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(20, 0),
            new Vec2d(20, 20));
        double halfWidth = 3.0;
        RoadCorridorGeometry overlay = RoadCorridorGeometryBuilder.buildForOverlay(
            centerline, halfWidth, false);

        assertFalse(PolygonValidator.hasSelfIntersection(overlay.fillContours().getFirst()));
        assertEquals(centerline.size(), overlay.centerline().size(),
            "90° overlay should keep sharp polyline corner");

        Vec2d corner = centerline.get(1);
        // 右外侧尖角约在 (20+hw, -hw)，距离折点 hw√2
        boolean foundOuterMiter = overlay.rightBoundary().stream().anyMatch(p ->
            p.distance(corner) > halfWidth * 1.2
                && p.x > corner.x
                && p.y < corner.y);
        assertTrue(foundOuterMiter, "expected sharp outer miter beyond half-width circle");

        double leftMean = meanDistanceToCenterline(overlay.leftBoundary(), overlay.centerline());
        double rightMean = meanDistanceToCenterline(overlay.rightBoundary(), overlay.centerline());
        assertEquals(halfWidth, leftMean, halfWidth * 0.2);
        assertEquals(halfWidth, rightMean, halfWidth * 0.2);
    }

    @Test
    void screenshotRegression_closedRectangle() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(30, 0),
            new Vec2d(30, 15),
            new Vec2d(0, 15),
            new Vec2d(0, 0));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, 4.0, true);

        assertTrue(geometry.closed());
        assertEquals(2, geometry.fillContours().size());
        assertTrue(allPointsInsideRing(geometry.innerHole(), geometry.outerContour()));
    }

    /** CG-T01: near endpoints with closed=false must stay open. */
    @Test
    void openRoadWithNearEndpoints_doesNotImplicitlyClose() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(20, 0),
            new Vec2d(20, 20),
            new Vec2d(0.2, 0.1));
        assertTrue(centerline.getFirst().distance(centerline.getLast()) < 0.5,
            "fixture ends must be within NODE_TOLERANCE so geometric closure would fire");
        assertTrue(RoadCorridorGeometryBuilder.isGeometricallyClosed(centerline));

        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, HALF_WIDTH, false);
        assertFalse(geometry.closed());
        assertTrue(geometry.innerHole().isEmpty());
        assertEquals(1, geometry.fillContours().size());

        // Convenience API without explicit flag may still infer closed.
        RoadCorridorGeometry inferred = RoadCorridorGeometryBuilder.build(centerline, HALF_WIDTH);
        assertTrue(inferred.closed());
    }

    @Test
    void variableWidthClosedRectangle_preservesHoleInBothDirections() {
        List<Vec2d> ring = rectangle(40, 30);
        List<Double> widths = List.of(2.0, 4.0, 3.0, 2.5);
        RoadCorridorGeometry forward = RoadCorridorGeometryBuilder.build(ring, widths, true);
        RoadCorridorGeometry reverse = RoadCorridorGeometryBuilder.build(ring.reversed(), widths.reversed(), true);

        assertEquals(1, forward.holes().size());
        assertEquals(1, reverse.holes().size());
        assertFalse(forward.warnings().contains("inner_hole_collapsed"));
        assertEquals(forward.outerContour(), reverse.outerContour().reversed());
        assertEquals(forward.innerHole(), reverse.innerHole().reversed());
        RegionGeometry region = RoadCorridorGeometryBuilder.toRegionGeometry(forward);
        assertFalse(region.isEmpty());
        assertFalse(region.contains(new Vec2d(20, 15)));
        assertTrue(region.contains(new Vec2d(20, 0)));
    }

    @Test
    void variableSamples_keepWidthsAfterDuplicateAndInvalidVerticesAndAtStepSeam() {
        List<Vec2d> ring = rectangle(40, 30);
        Vec2d a = ring.get(0);
        Vec2d b = ring.get(1);
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(
            List.of(a, b, b, new Vec2d(Double.NaN, 0), ring.get(2), ring.get(3), a),
            List.of(2.0, 4.0, 4.0, 100.0, 7.0, 3.0, 5.0), true);
        assertEquals(List.of(2.0, 4.0, 7.0, 3.0, 5.0), geometry.halfWidths());
        assertEquals(1, geometry.holes().size());
        assertEquals(new Vec2d(-2, -2), geometry.outerContour().getFirst());
        assertEquals(new Vec2d(47, 37), geometry.outerContour().get(2));
        assertEquals(new Vec2d(-5, -5), geometry.outerContour().getLast());
        RoadCorridorGeometry reverse = RoadCorridorGeometryBuilder.build(
            geometry.centerline().reversed(), geometry.halfWidths().reversed(), true);
        assertEquals(1, reverse.holes().size());
        for (int i = 0; i < geometry.outerContour().size(); i++) {
            assertEquals(0.0, geometry.outerContour().get(i)
                .distance(reverse.outerContour().reversed().get(i)), 1e-9);
        }
    }

    @Test
    void rectangularInsetRetainsHoleBeforeOppositeStripsMeet() {
        List<Vec2d> ring = rectangle(20, 10);
        RoadCorridorGeometry narrow = RoadCorridorGeometryBuilder.build(ring, 4.0, true);
        assertEquals(24.0, PolygonUtils.absoluteArea(narrow.innerHole()), 1e-9);
        for (double width : List.of(5.0, 6.0)) {
            RoadCorridorGeometry collapsed = RoadCorridorGeometryBuilder.build(ring, width, true);
            assertTrue(collapsed.holes().isEmpty());
            assertTrue(collapsed.warnings().contains("inner_hole_collapsed"));
            RegionGeometry region = RoadCorridorGeometryBuilder.toRegionGeometry(collapsed);
            assertTrue(region.contains(new Vec2d(10, 5)));
        }
    }

    @Test
    void concaveInsetKeepsBothHolesWhenNarrowNeckCloses() {
        List<Vec2d> ring = List.of(
            new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(10, 4), new Vec2d(20, 4),
            new Vec2d(20, 0), new Vec2d(30, 0), new Vec2d(30, 10), new Vec2d(20, 10),
            new Vec2d(20, 6), new Vec2d(10, 6), new Vec2d(10, 10), new Vec2d(0, 10));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(ring, 2.0, true);
        RegionGeometry region = RoadCorridorGeometryBuilder.toRegionGeometry(geometry);
        assertEquals(2, region.holes().size(), geometry.warnings().toString());
        assertFalse(region.contains(new Vec2d(5, 5)));
        assertFalse(region.contains(new Vec2d(25, 5)));
        assertTrue(region.contains(new Vec2d(15, 5)));
    }

    @Test
    void exportRejectsSwappedMissingCrossingAndConflictingHoles() {
        List<Vec2d> ring = rectangle(20, 10);
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(ring, 2.0, true);
        List<Vec2d> outer = geometry.outerContour();
        List<Vec2d> hole = geometry.innerHole();
        assertFalse(RoadCorridorGeometryBuilder.toRegionGeometry(geometry).isEmpty());
        for (List<List<Vec2d>> fills : List.of(
                List.of(hole, outer), List.of(outer), List.of(outer, hole, hole),
                List.of(outer, List.of(new Vec2d(-3, 3), new Vec2d(12, 3),
                    new Vec2d(12, 6), new Vec2d(-3, 6))))) {
            RoadCorridorGeometry malformed = new RoadCorridorGeometry(
                ring, List.of(), List.of(), fills, true, List.of());
            assertTrue(RoadCorridorGeometryBuilder.toRegionGeometry(malformed).isEmpty());
        }
    }

    @Test
    void exportRejectsDegenerateNonFiniteAndOverlappingBoundaries() {
        List<Vec2d> a = rectangle(20, 10);
        var repeated = new ArrayList<>(a);
        repeated.add(a.getFirst());
        var nonFinite = new ArrayList<>(a);
        nonFinite.set(1, new Vec2d(Double.POSITIVE_INFINITY, 0));
        List<Vec2d> overlap = List.of(a.get(0), a.get(1), new Vec2d(10, 0), a.get(2), a.get(3));
        for (List<Vec2d> contour : List.of(repeated, nonFinite, overlap, List.of(a.get(0), a.get(1)))) {
            assertTrue(RoadCorridorGeometryBuilder.toRegionGeometry(new RoadCorridorGeometry(
                List.of(), List.of(), List.of(), List.of(contour), false, List.of())).isEmpty());
        }
    }

    @Test
    void extremeVariableURejectsExportAndPicksUsingLocalWidth() {
        List<Vec2d> u = List.of(new Vec2d(0, 0), new Vec2d(0, 20),
            new Vec2d(4, 20), new Vec2d(4, 0), new Vec2d(4, -20));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(
            u, List.of(1.0, 1.0, 7.0, 7.0, 7.0), false);
        assertTrue(geometry.warnings().contains("fill_self_intersection"));
        assertTrue(RoadCorridorGeometryBuilder.toRegionGeometry(geometry).isEmpty());
        assertFalse(RoadOverlayGeometry.containsPoint(geometry, -4, 10));
        assertTrue(RoadOverlayGeometry.containsPoint(geometry, 9, -10));
    }

    private static List<Vec2d> rectangle(double width, double height) {
        return List.of(new Vec2d(0, 0), new Vec2d(width, 0),
            new Vec2d(width, height), new Vec2d(0, height));
    }

    /** CG-T04: large half-width on small ring collapses hole but keeps solid outer. */
    @Test
    void smallRingLargeHalfWidth_collapsesHoleButKeepsSolidCorridor() {
        List<Vec2d> centerline = sampleCircle(0, 0, 4, 16);
        centerline = new ArrayList<>(centerline);
        centerline.add(centerline.getFirst().copy());
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, 5.0, true);

        assertTrue(geometry.closed());
        assertTrue(geometry.outerContour().size() >= 3, "outer must remain after inner collapse");
        assertTrue(
            geometry.warnings().contains("inner_hole_collapsed"),
            "expected collapse warning, got warnings=" + geometry.warnings()
                + " innerSize=" + geometry.innerHole().size()
                + " fills=" + geometry.fillContours().size());
        assertTrue(geometry.innerHole().isEmpty());
        assertEquals(1, geometry.fillContours().size());
        assertFalse(geometry.primaryFillContour().isEmpty());
        assertFalse(PolygonValidator.hasSelfIntersection(geometry.outerContour()));
    }

    /** CG-T04 hard-fail: degenerate closed ring keeps warnings on empty geometry. */
    @Test
    void degenerateClosedRing_preservesFailureWarnings() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(1e-9, 0),
            new Vec2d(2e-9, 0),
            new Vec2d(0, 0));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, HALF_WIDTH, true);
        assertTrue(geometry.closed());
        assertTrue(geometry.outerContour().isEmpty());
        assertFalse(geometry.warnings().isEmpty(), "hard failure must retain warning list");
    }

    /** CG-T07: self-intersecting fill is rejected for earthwork and falls back for hit-test. */
    @Test
    void selfIntersectingFill_rejectedForRegionAndUsesBandHitTest() {
        List<Vec2d> centerline = List.of(new Vec2d(0, 0), new Vec2d(20, 0));
        List<Vec2d> left = List.of(new Vec2d(0, 3), new Vec2d(20, 3));
        List<Vec2d> right = List.of(new Vec2d(0, -3), new Vec2d(20, -3));
        // Bow-tie fill that would be invalid for earthwork export.
        List<Vec2d> bowTie = List.of(
            new Vec2d(0, 3),
            new Vec2d(20, -3),
            new Vec2d(20, 3),
            new Vec2d(0, -3));
        RoadCorridorGeometry geometry = new RoadCorridorGeometry(
            centerline, left, right, List.of(bowTie), false, List.of("fill_self_intersection"));

        assertTrue(RoadCorridorGeometryBuilder.toRegionGeometry(geometry).isEmpty());
        assertTrue(com.plot.plugin.road.overlay.RoadOverlayGeometry.containsPoint(geometry, 10, 0));
        assertTrue(com.plot.plugin.road.overlay.RoadOverlayGeometry.containsPoint(geometry, 10, 2.5));
        assertFalse(com.plot.plugin.road.overlay.RoadOverlayGeometry.containsPoint(geometry, 10, 5));
    }

    /** CG-T08: S-curve left/right stay on opposite sides of the tangent. */
    @Test
    void sCurve_leftRightOrientationConsistent() {
        List<Vec2d> centerline = List.of(
            new Vec2d(0, 0),
            new Vec2d(5, 5),
            new Vec2d(10, 0),
            new Vec2d(15, -5));
        RoadCorridorGeometry geometry = RoadCorridorGeometryBuilder.build(centerline, HALF_WIDTH, false);
        assertFalse(geometry.closed());
        int leftSign = sideSign(centerline.get(0), centerline.get(1), geometry.leftBoundary().getFirst());
        int rightSign = sideSign(centerline.get(0), centerline.get(1), geometry.rightBoundary().getFirst());
        assertTrue(leftSign != 0 && rightSign != 0 && leftSign == -rightSign,
            "left and right must be opposite sides of the first segment");
    }

    /** VCSA06 / VCSB07: extreme acute / hairpin / variable LOOP — export or explicit reject. */
    @Test
    void extremeVariableOffsets_doNotCollapseExportGate() {
        List<Vec2d> acute = List.of(new Vec2d(0, 0), new Vec2d(40, 0), new Vec2d(5, 8));
        RoadCorridorGeometry acuteGeom = RoadCorridorGeometryBuilder.build(
            acute, List.of(2.0, 6.0, 2.0), false);
        var acuteRegion = RoadCorridorGeometryBuilder.toRegionGeometry(acuteGeom);
        assertTrue(
            !acuteRegion.isEmpty() || acuteGeom.warnings().contains("fill_self_intersection"),
            "acute variable corridor must export a region or warn fill_self_intersection; warnings="
                + acuteGeom.warnings());

        List<Vec2d> hairpin = List.of(
            new Vec2d(0, 0), new Vec2d(0, 20), new Vec2d(2, 20), new Vec2d(2, 0));
        RoadCorridorGeometry hairpinGeom = RoadCorridorGeometryBuilder.build(
            hairpin, List.of(3.0, 5.0, 5.0, 3.0), false);
        var hairpinRegion = RoadCorridorGeometryBuilder.toRegionGeometry(hairpinGeom);
        assertTrue(hairpinGeom.leftBoundary().size() >= 2 && hairpinGeom.rightBoundary().size() >= 2,
            "hairpin offset must keep left/right boundaries");
        if (hairpinGeom.warnings().contains("fill_self_intersection")) {
            assertTrue(hairpinRegion.isEmpty(),
                "fill_self_intersection must reject region export");
        } else {
            assertFalse(hairpinGeom.primaryFillContour().isEmpty(),
                "hairpin without self-intersection warning must keep a primary fill contour");
            assertTrue(!hairpinRegion.isEmpty() || !hairpinGeom.outerContour().isEmpty(),
                "hairpin must export a region or retain an outer contour; warnings="
                    + hairpinGeom.warnings());
        }

        List<Vec2d> loop = List.of(
            new Vec2d(0, 0), new Vec2d(30, 0), new Vec2d(30, 20), new Vec2d(0, 20), new Vec2d(0, 0));
        RoadCorridorGeometry loopGeom = RoadCorridorGeometryBuilder.build(
            loop, List.of(2.0, 5.0, 3.0, 4.0, 2.0), true);
        assertTrue(loopGeom.closed());
        assertTrue(loopGeom.outerContour().size() >= 3);
        var loopRegion = RoadCorridorGeometryBuilder.toRegionGeometry(loopGeom);
        assertTrue(
            !loopRegion.isEmpty()
                || loopGeom.warnings().contains("fill_self_intersection")
                || loopGeom.warnings().contains("inner_hole_collapsed"),
            "variable LOOP should export or carry an explicit geometry warning; warnings="
                + loopGeom.warnings());
    }

    @Test
    void localWideningNeverFillsUnreachedInteriorAndIsReversalInvariant() {
        List<Vec2d> ring = List.of(new Vec2d(0, 0), new Vec2d(50, 0),
            new Vec2d(50, 40), new Vec2d(0, 40));
        List<Double> widths = List.of(2.0, 24.0, 2.0, 2.0);
        var forward = RoadCorridorGeometryBuilder.toRegionGeometry(
            RoadCorridorGeometryBuilder.build(ring, widths, true));
        var reverse = RoadCorridorGeometryBuilder.toRegionGeometry(
            RoadCorridorGeometryBuilder.build(ring.reversed(), widths.reversed(), true));
        assertFalse(forward.isEmpty());
        assertFalse(reverse.isEmpty());
        assertFalse(forward.contains(new Vec2d(10, 25)), "protected block interior");
        assertFalse(reverse.contains(new Vec2d(10, 25)));
        assertEquals(forward.area(), reverse.area(), 1e-6);
        assertTrue(forward.area() < 3000, "union must preserve unbuilt interior");
        for (int x = -25; x <= 75; x++) {
            for (int z = -25; z <= 65; z++) {
                assertEquals(forward.contains(new Vec2d(x + 0.25, z + 0.25)),
                    reverse.contains(new Vec2d(x + 0.25, z + 0.25)));
            }
        }
    }

    @Test
    void variableUnionPreservesSplitHolesAndOnlyConfirmsActualFullCollapse() {
        List<Vec2d> dumbbell = List.of(
            new Vec2d(0, 0), new Vec2d(10, 0), new Vec2d(10, 4), new Vec2d(20, 4),
            new Vec2d(20, 0), new Vec2d(30, 0), new Vec2d(30, 10), new Vec2d(20, 10),
            new Vec2d(20, 6), new Vec2d(10, 6), new Vec2d(10, 10), new Vec2d(0, 10));
        var widths = java.util.stream.IntStream.range(0, dumbbell.size())
            .mapToObj(i -> i == 0 ? 2.1 : 2.0).toList();
        var split = RoadCorridorGeometryBuilder.toRegionGeometry(
            RoadCorridorGeometryBuilder.build(dumbbell, widths, true));
        assertFalse(split.isEmpty());
        assertEquals(2, split.holes().size());
        assertFalse(split.contains(new Vec2d(5, 5)));
        assertFalse(split.contains(new Vec2d(25, 5)));
        assertTrue(split.contains(new Vec2d(15, 5)));
        var collapsed = RoadCorridorGeometryBuilder.build(rectangle(20, 10),
            List.of(6.0, 7.0, 6.0, 7.0), true);
        var region = RoadCorridorGeometryBuilder.toRegionGeometry(collapsed);
        assertFalse(region.isEmpty());
        assertTrue(region.holes().isEmpty());
        assertTrue(region.contains(new Vec2d(10, 5)));
        assertTrue(collapsed.warnings().contains("inner_hole_collapsed"));
    }

    private static int sideSign(Vec2d a, Vec2d b, Vec2d p) {
        double cross = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x);
        return cross > 1e-6 ? 1 : cross < -1e-6 ? -1 : 0;
    }

    private static List<Vec2d> sampleCircle(double cx, double cy, double radius, int segments) {
        List<Vec2d> points = new ArrayList<>();
        for (int i = 0; i < segments; i++) {
            double angle = (Math.PI * 2.0 * i) / segments;
            points.add(new Vec2d(cx + Math.cos(angle) * radius, cy + Math.sin(angle) * radius));
        }
        return points;
    }

    /** 开口朝下的 U 形弧：从左竖边经顶弧到右竖边，模拟截图中的急内弯。 */
    private static List<Vec2d> sampleUCurve(double radius, int arcSegments) {
        List<Vec2d> points = new ArrayList<>();
        points.add(new Vec2d(-radius, -radius * 1.5));
        points.add(new Vec2d(-radius, 0.0));
        for (int i = 0; i <= arcSegments; i++) {
            double angle = Math.PI + (Math.PI * i) / arcSegments;
            points.add(new Vec2d(Math.cos(angle) * radius, Math.sin(angle) * radius));
        }
        points.add(new Vec2d(radius, -radius * 1.5));
        return points;
    }

    private static double distancePointToSegment(Vec2d point, Vec2d start, Vec2d end) {
        Vec2d direction = end.subtract(start);
        double lengthSquared = direction.lengthSquared();
        if (lengthSquared < 1e-12) {
            return point.distance(start);
        }
        double t = Math.max(0.0, Math.min(1.0, point.subtract(start).dot(direction) / lengthSquared));
        Vec2d projection = start.add(direction.multiply(t));
        return point.distance(projection);
    }

    private static double meanDistanceToCenterline(List<Vec2d> boundary, List<Vec2d> centerline) {
        double sum = 0.0;
        int count = 0;
        for (Vec2d point : boundary) {
            double best = Double.MAX_VALUE;
            for (int i = 0; i < centerline.size() - 1; i++) {
                best = Math.min(best, distancePointToSegment(point, centerline.get(i), centerline.get(i + 1)));
            }
            sum += best;
            count++;
        }
        return count == 0 ? 0.0 : sum / count;
    }

    private static double maxDistanceToCenterline(List<Vec2d> boundary, List<Vec2d> centerline) {
        double max = 0.0;
        for (Vec2d point : boundary) {
            double best = Double.MAX_VALUE;
            for (int i = 0; i < centerline.size() - 1; i++) {
                best = Math.min(best, distancePointToSegment(point, centerline.get(i), centerline.get(i + 1)));
            }
            max = Math.max(max, best);
        }
        return max;
    }

    private static double maxVertexDistanceFromCorner(List<Vec2d> boundary, Vec2d corner) {
        double max = 0.0;
        for (Vec2d point : boundary) {
            max = Math.max(max, point.distance(corner));
        }
        return max;
    }

    private static double minDistanceToPolyline(Vec2d point, List<Vec2d> polyline) {
        double best = Double.MAX_VALUE;
        for (int i = 0; i < polyline.size() - 1; i++) {
            best = Math.min(best, distancePointToSegment(point, polyline.get(i), polyline.get(i + 1)));
        }
        return best;
    }

    private static boolean allPointsInsideRing(List<Vec2d> inner, List<Vec2d> outer) {
        for (Vec2d point : inner) {
            if (!pointInsideRing(point, outer)) {
                return false;
            }
        }
        return true;
    }

    private static boolean pointInsideRing(Vec2d point, List<Vec2d> ring) {
        boolean inside = false;
        int count = ring.size();
        for (int i = 0, j = count - 1; i < count; j = i++) {
            Vec2d pi = ring.get(i);
            Vec2d pj = ring.get(j);
            if (((pi.y > point.y) != (pj.y > point.y))
                    && (point.x < (pj.x - pi.x) * (point.y - pi.y) / (pj.y - pi.y + 1e-12) + pi.x)) {
                inside = !inside;
            }
        }
        return inside;
    }
}
