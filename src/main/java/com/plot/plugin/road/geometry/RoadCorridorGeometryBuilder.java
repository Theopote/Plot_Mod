package com.plot.plugin.road.geometry;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.RegionGeometry;
import com.plot.core.geometry.polygon.PolygonBoolean;
import com.plot.core.geometry.polygon.PolygonNormalizer;
import com.plot.core.geometry.polygon.PolygonOffset;
import com.plot.core.geometry.polygon.PolygonUtils;
import com.plot.core.geometry.polygon.PolygonValidator;
import com.plot.plugin.road.RoadGeometryUtils;
import com.plot.plugin.road.RoadNetworkBuilder;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 根据中心线与半宽生成道路走廊二维几何。 */
public final class RoadCorridorGeometryBuilder {
    private RoadCorridorGeometryBuilder() {
    }

    /**
     * Pure-geometry convenience: infer closure from endpoint proximity only when no
     * explicit topology flag is available.
     */
    public static RoadCorridorGeometry build(List<Vec2d> centerline, double halfWidth) {
        return build(centerline, halfWidth, isGeometricallyClosed(centerline));
    }

    public static RoadCorridorGeometry build(List<Vec2d> centerline, double halfWidth, boolean closed) {
        if (centerline == null || centerline.size() < 2 || !Double.isFinite(halfWidth) || halfWidth <= 0.0) {
            return empty(centerline, closed, List.of());
        }
        // Honor explicit closed; do not OR with geometric proximity.
        if (closed) {
            return buildClosed(centerline, halfWidth);
        }
        return buildOpen(centerline, halfWidth, OpenPolylineOffset.JoinStyle.MITER);
    }

    /**
     * 画布叠加层走廊：折线外侧保留尖角斜接，按半宽等距偏移（不倒圆角）。
     * <p>
     * 斜接限制略高于生成路径默认值，避免常见 Z/锐折外侧被 bevel 切成钝角；
     * 极端长刀尖仍会按限制切 bevel。
     */
    public static RoadCorridorGeometry buildForOverlay(
            List<Vec2d> centerline,
            double halfWidth,
            boolean closed) {
        if (centerline == null || centerline.size() < 2 || !Double.isFinite(halfWidth) || halfWidth <= 0.0) {
            return empty(centerline, closed, List.of());
        }
        if (closed) {
            return buildClosed(centerline, halfWidth);
        }
        return buildOpen(centerline, halfWidth, OpenPolylineOffset.JoinStyle.MITER, 8.0);
    }

    /**
     * 按中心线顶点半宽生成走廊（可变横断面叠加层）。半宽列表须与中心线等长；
     * 若全部相等则回退到等距偏移。
     */
    public static RoadCorridorGeometry build(
            List<Vec2d> centerline,
            List<Double> halfWidths,
            boolean closed) {
        if (centerline == null
                || halfWidths == null
                || centerline.size() < 2
                || halfWidths.size() != centerline.size()) {
            return empty(centerline, closed, List.of());
        }
        List<Vec2d> points = new ArrayList<>();
        List<Double> widths = new ArrayList<>();
        for (int i = 0; i < centerline.size(); i++) {
            Vec2d point = centerline.get(i);
            if (!PolygonUtils.isFinite(point)) {
                continue;
            }
            Double width = halfWidths.get(i);
            if (width == null || !Double.isFinite(width) || width < 0) {
                return empty(centerline, closed, List.of("invalid_half_width"));
            }
            if (!points.isEmpty() && points.getLast().distance(point) <= PolygonUtils.DEFAULT_EPSILON) {
                // Keep the wider sample at a coincident station.
                widths.set(widths.size() - 1, Math.max(widths.getLast(), width));
                continue;
            }
            points.add(point);
            widths.add(width);
        }
        if (points.size() < 2) {
            return empty(points, closed, List.of("degenerate_centerline"));
        }
        double first = widths.getFirst();
        if (widths.stream().allMatch(width -> Math.abs(width - first) <= 1e-6)) {
            return buildForOverlay(points, first, closed);
        }
        if (closed) {
            Double seamWidth = null;
            if (points.getFirst().distance(points.getLast()) <= PolygonUtils.CLOSE_RING_EPSILON) {
                points.removeLast();
                seamWidth = widths.removeLast();
            }
            return buildVariableClosed(points, widths, seamWidth);
        }
        return buildVariableOpen(points, widths, false);
    }

    private static RoadCorridorGeometry buildVariableOpen(
            List<Vec2d> centerline,
            List<Double> halfWidths,
            boolean closed) {
        List<Double> leftDistances = new ArrayList<>(halfWidths.size());
        List<Double> rightDistances = new ArrayList<>(halfWidths.size());
        for (double halfWidth : halfWidths) {
            double safe = Math.max(0.0, halfWidth);
            leftDistances.add(safe);
            rightDistances.add(-safe);
        }
        OpenPolylineOffset.OffsetResult left = OpenPolylineOffset.offsetVariable(centerline, leftDistances);
        OpenPolylineOffset.OffsetResult right = OpenPolylineOffset.offsetVariable(centerline, rightDistances);
        List<String> warnings = new ArrayList<>(left.warnings());
        warnings.addAll(right.warnings());
        if (left.points().size() < 2 || right.points().size() < 2) {
            warnings.add("variable_open_offset_failed");
            return new RoadCorridorGeometry(centerline, left.points(), right.points(),
                List.of(), closed, warnings, halfWidths);
        }
        List<Vec2d> fill = composeOpenFill(left.points(), right.points());
        if (PolygonValidator.hasSelfIntersection(fill)) {
            warnings.add("fill_self_intersection");
        }
        List<Vec2d> sanitized = OpenPolylineOffset.sanitizeOpenCenterline(centerline);
        return new RoadCorridorGeometry(
            sanitized,
            left.points(),
            right.points(),
            List.of(fill),
            false,
            warnings, halfWidths);
    }

    private static RoadCorridorGeometry buildVariableClosed(
            List<Vec2d> ring, List<Double> widths, Double seamWidth) {
        if (!PolygonValidator.isStrictRing(ring)) {
            return empty(ring, true, List.of("invalid_closed_ring"));
        }
        // At a STEP seam the incoming endpoint and outgoing start use their own widths.
        boolean stepped = seamWidth != null && Math.abs(seamWidth - widths.getFirst()) > 1e-6;
        List<Vec2d> centerline = new ArrayList<>(ring);
        List<Double> sampleWidths = new ArrayList<>(widths);
        if (stepped) {
            centerline.add(ring.getFirst());
            sampleWidths.add(seamWidth);
        }
        List<Double> negative = widths.stream().map(width -> -width).toList();
        OpenPolylineOffset.OffsetResult left = OpenPolylineOffset.offsetVariableClosed(ring, widths);
        OpenPolylineOffset.OffsetResult right = OpenPolylineOffset.offsetVariableClosed(ring, negative);
        List<String> warnings = new ArrayList<>(left.warnings());
        warnings.addAll(right.warnings());
        if (left.points().size() != ring.size() || right.points().size() != ring.size()
                || (stepped && widths.getFirst() <= PolygonUtils.DEFAULT_EPSILON)) {
            warnings.add("variable_closed_offset_failed");
            return new RoadCorridorGeometry(centerline, List.of(), List.of(), List.of(), true, warnings, sampleWidths);
        }
        List<Vec2d> leftPoints = new ArrayList<>(left.points());
        List<Vec2d> rightPoints = new ArrayList<>(right.points());
        if (stepped) {
            Vec2d start = ring.getFirst();
            double ratio = seamWidth / widths.getFirst();
            leftPoints.add(start.add(leftPoints.getFirst().subtract(start).multiply(ratio)));
            rightPoints.add(start.add(rightPoints.getFirst().subtract(start).multiply(ratio)));
        }
        boolean ccw = PolygonUtils.isCounterClockwise(ring);
        List<Vec2d> outer = ccw ? rightPoints : leftPoints;
        List<Vec2d> inner = ccw ? leftPoints : rightPoints;
        boolean valid = PolygonValidator.isStrictRing(outer) && PolygonValidator.isStrictRing(inner)
            && strictlyContains(outer, ring) && strictlyContains(ring, inner);
        for (int i = 0; valid && i < ring.size(); i++) {
            int next = (i + 1) % ring.size();
            int offsetNext = stepped && next == 0 ? ring.size() : next;
            Vec2d direction = ring.get(next).subtract(ring.get(i));
            valid = inner.get(offsetNext).subtract(inner.get(i)).dot(direction) > 0
                && outer.get(offsetNext).subtract(outer.get(i)).dot(direction) > 0;
        }
        if (!valid) {
            Area union = variableClosedStripUnion(ring, widths, seamWidth);
            List<List<Vec2d>> contours = new ArrayList<>();
            appendAreaContours(union, contours);
            contours.sort(java.util.Comparator.comparingDouble(
                (List<Vec2d> contour) -> PolygonUtils.absoluteArea(contour)).reversed());
            if (!contours.isEmpty()) {
                List<String> solvedWarnings = new ArrayList<>(warnings);
                if (contours.size() == 1) {
                    solvedWarnings.add("inner_hole_collapsed");
                }
                RoadCorridorGeometry solved = new RoadCorridorGeometry(
                    centerline, leftPoints, rightPoints, contours, true, solvedWarnings, sampleWidths);
                if (!toRegionGeometry(solved).isEmpty()) {
                    return solved;
                }
            }
            warnings.add("variable_closed_offset_failed");
            return new RoadCorridorGeometry(
                centerline, leftPoints, rightPoints, List.of(), true, warnings, sampleWidths);
        }
        return new RoadCorridorGeometry(centerline, leftPoints, rightPoints,
            List.of(outer, inner), true, warnings, sampleWidths);
    }

    /** Union actual edge strips and bounded corner joins, preserving every interior contour. */
    private static Area variableClosedStripUnion(List<Vec2d> ring, List<Double> widths, Double seamWidth) {
        Area union = new Area();
        List<Vec2d> normals = new ArrayList<>();
        int n = ring.size();
        for (int i = 0; i < n; i++) {
            int next = (i + 1) % n;
            Vec2d a = ring.get(i);
            Vec2d b = ring.get(next);
            Vec2d edge = b.subtract(a);
            Vec2d normal = new Vec2d(-edge.y, edge.x).multiply(1.0 / edge.length());
            normals.add(normal);
            double w0 = widths.get(i);
            double w1 = next == 0 && seamWidth != null ? seamWidth : widths.get(next);
            union.add(new Area(pathOf(List.of(a.add(normal.multiply(w0)), b.add(normal.multiply(w1)),
                b.subtract(normal.multiply(w1)), a.subtract(normal.multiply(w0))))));
        }
        for (int i = 0; i < n; i++) {
            Vec2d vertex = ring.get(i);
            Vec2d inNormal = normals.get((i + n - 1) % n);
            Vec2d outNormal = normals.get(i);
            double incoming = i == 0 && seamWidth != null ? seamWidth : widths.get(i);
            double outgoing = widths.get(i);
            double denominator = 1.0 + inNormal.dot(outNormal);
            Vec2d sum = inNormal.add(outNormal);
            double factor = denominator > PolygonUtils.DEFAULT_EPSILON
                    && sum.length() <= PolygonUtils.DEFAULT_MITER_LIMIT * denominator
                ? 1.0 / denominator : 0.5;
            for (int side : new int[]{-1, 1}) {
                Vec2d in = vertex.add(inNormal.multiply(side * incoming));
                Vec2d joinIn = vertex.add(sum.multiply(side * incoming * factor));
                Vec2d joinOut = vertex.add(sum.multiply(side * outgoing * factor));
                Vec2d out = vertex.add(outNormal.multiply(side * outgoing));
                // Separate triangles keep union semantics even across a STEP seam.
                for (List<Vec2d> triangle : List.of(List.of(vertex, in, joinIn),
                        List.of(vertex, joinIn, joinOut), List.of(vertex, joinOut, out))) {
                    union.add(new Area(pathOf(triangle)));
                }
            }
        }
        return union;
    }

    private static boolean strictlyContains(List<Vec2d> outer, List<Vec2d> inner) {
        return PolygonBoolean.contains(outer, inner.getFirst())
            && !PolygonValidator.boundariesTouch(outer, inner);
    }

    public static boolean isGeometricallyClosed(List<Vec2d> centerline) {
        if (centerline == null || centerline.size() < 3) {
            return false;
        }
        return RoadGeometryUtils.pointsNear(
            centerline.getFirst(),
            centerline.getLast(),
            RoadNetworkBuilder.NODE_TOLERANCE);
    }

    /** Validates raw contours before RegionGeometry can normalize them. */
    public static RegionGeometry toRegionGeometry(RoadCorridorGeometry geometry) {
        if (geometry == null || geometry.warnings().contains("fill_self_intersection")) {
            return RegionGeometry.empty();
        }
        List<Vec2d> outer = geometry.primaryFillContour();
        List<List<Vec2d>> holes = geometry.holes();
        if (!PolygonValidator.isStrictRing(outer)
                || (!geometry.closed() && geometry.fillContours().size() != 1)
                || (geometry.closed() && holes.isEmpty()
                    && !geometry.warnings().contains("inner_hole_collapsed"))) {
            return RegionGeometry.empty();
        }
        if (!validHoles(outer, holes)) {
            return RegionGeometry.empty();
        }
        // RegionGeometry.area subtracts absolute hole areas from the signed outer.
        // Export a consistent outer winding for either centerline direction.
        List<Vec2d> exportOuter = PolygonNormalizer.normalizeWinding(outer, PolygonUtils.Winding.COUNTER_CLOCKWISE);
        RegionGeometry region = RegionGeometry.of(exportOuter, holes);
        List<List<Vec2d>> normalized = region.holes();
        if (normalized.size() != holes.size()
                || (!normalized.equals(holes) && !validHoles(outer, normalized))) {
            return RegionGeometry.empty();
        }
        return region;
    }

    private static boolean validHoles(List<Vec2d> outer, List<List<Vec2d>> holes) {
        for (int i = 0; i < holes.size(); i++) {
            List<Vec2d> hole = holes.get(i);
            if (!PolygonValidator.isStrictRing(hole) || !strictlyContains(outer, hole)) {
                return false;
            }
            for (int j = 0; j < i; j++) {
                List<Vec2d> other = holes.get(j);
                if (PolygonValidator.boundariesTouch(hole, other)
                        || PolygonBoolean.contains(hole, other.getFirst())
                        || PolygonBoolean.contains(other, hole.getFirst())) {
                    return false;
                }
            }
        }
        return true;
    }

    private static RoadCorridorGeometry buildOpen(
            List<Vec2d> centerline,
            double halfWidth,
            OpenPolylineOffset.JoinStyle joinStyle) {
        return buildOpen(centerline, halfWidth, joinStyle, PolygonUtils.DEFAULT_MITER_LIMIT);
    }

    private static RoadCorridorGeometry buildOpen(
            List<Vec2d> centerline,
            double halfWidth,
            OpenPolylineOffset.JoinStyle joinStyle,
            double miterLimit) {
        List<Vec2d> sanitized = OpenPolylineOffset.sanitizeOpenCenterline(centerline);
        if (sanitized.size() < 2) {
            return empty(centerline, false, List.of());
        }

        double safeMiterLimit = miterLimit > 0.0 ? miterLimit : PolygonUtils.DEFAULT_MITER_LIMIT;
        OpenPolylineOffset.OffsetResult left = OpenPolylineOffset.offset(
            sanitized, halfWidth, safeMiterLimit, joinStyle);
        OpenPolylineOffset.OffsetResult right = OpenPolylineOffset.offset(
            sanitized, -halfWidth, safeMiterLimit, joinStyle);
        if (left.points().size() < 2 || right.points().size() < 2) {
            return empty(sanitized, false, List.of());
        }

        List<String> warnings = new ArrayList<>();
        warnings.addAll(left.warnings());
        warnings.addAll(right.warnings());

        List<Vec2d> fill = composeOpenFill(left.points(), right.points());
        if (PolygonValidator.hasSelfIntersection(fill)) {
            warnings.add("fill_self_intersection");
        }

        return new RoadCorridorGeometry(
            sanitized,
            left.points(),
            right.points(),
            List.of(fill),
            false,
            warnings, Collections.nCopies(sanitized.size(), halfWidth));
    }

    private static List<Vec2d> composeOpenFill(List<Vec2d> left, List<Vec2d> right) {
        List<Vec2d> fill = new ArrayList<>(left.size() + right.size());
        fill.addAll(left);
        for (int index = right.size() - 1; index >= 0; index--) {
            fill.add(right.get(index).copy());
        }
        return fill;
    }

    private static RoadCorridorGeometry buildClosed(List<Vec2d> centerline, double halfWidth) {
        List<Vec2d> ring = sanitizeClosedRing(centerline);
        if (!PolygonValidator.isStrictRing(ring)) {
            return empty(centerline, true, List.of("degenerate_closed_ring"));
        }
        List<Vec2d> ccw = PolygonNormalizer.normalizeWinding(ring, PolygonUtils.Winding.COUNTER_CLOCKWISE);
        PolygonOffset.OffsetResult offset = PolygonOffset.offsetOutward(ring, halfWidth);
        List<Vec2d> outer = offset.pointsOrEmpty();
        List<Double> widths = Collections.nCopies(ring.size(), halfWidth);
        List<String> warnings = new ArrayList<>(offset.warnings());
        if (!PolygonValidator.isStrictRing(outer) || !strictlyContains(outer, ring)) {
            Area expanded = new Area(pathOf(ccw));
            expanded.add(offsetBand(ccw, -halfWidth));
            List<List<Vec2d>> expandedContours = new ArrayList<>();
            appendAreaContours(expanded, expandedContours);
            if (expandedContours.size() != 1 || !PolygonValidator.isStrictRing(expandedContours.getFirst())
                    || !strictlyContains(expandedContours.getFirst(), ring)) {
                warnings.add("closed_offset_failed");
                return new RoadCorridorGeometry(ring, List.of(), List.of(), List.of(), true, warnings, widths);
            }
            outer = expandedContours.getFirst();
            warnings.add("closed_outer_union");
        }

        List<List<Vec2d>> contours = new ArrayList<>();
        contours.add(outer);
        if (isConvex(ccw)) {
            List<Vec2d> inset = clipConvexInset(ccw, halfWidth);
            if (inset.size() >= 3 && PolygonUtils.absoluteArea(inset) > 0) {
                contours.add(PolygonNormalizer.normalizeOutline(inset));
            }
        } else {
            Area interior = new Area(pathOf(ccw));
            interior.subtract(offsetBand(ccw, halfWidth));
            appendAreaContours(interior, contours);
        }
        if (contours.size() == 1) {
            warnings.add("inner_hole_collapsed");
        }
        RoadCorridorGeometry geometry = new RoadCorridorGeometry(
            ring, outer, contours.size() > 1 ? contours.get(1) : List.of(), contours, true, warnings, widths);
        if (toRegionGeometry(geometry).isEmpty()) {
            warnings.add("closed_inset_unresolved");
            return new RoadCorridorGeometry(ring, outer, List.of(), List.of(), true, warnings, widths);
        }
        return geometry;
    }

    private static boolean isConvex(List<Vec2d> ccw) {
        for (int i = 0; i < ccw.size(); i++) {
            Vec2d a = ccw.get(i);
            Vec2d b = ccw.get((i + 1) % ccw.size());
            Vec2d c = ccw.get((i + 2) % ccw.size());
            if (b.subtract(a).cross(c.subtract(b)) < 0.0) {
                return false;
            }
        }
        return true;
    }

    /** Intersects the inward-shifted edge half-planes of a convex ring. */
    private static List<Vec2d> clipConvexInset(List<Vec2d> ccw, double width) {
        List<Vec2d> remaining = ccw;
        for (int i = 0; i < ccw.size() && !remaining.isEmpty(); i++) {
            Vec2d a = ccw.get(i);
            Vec2d direction = ccw.get((i + 1) % ccw.size()).subtract(a);
            Vec2d normal = new Vec2d(-direction.y, direction.x).multiply(1.0 / direction.length());
            List<Vec2d> clipped = new ArrayList<>();
            Vec2d previous = remaining.getLast();
            double before = previous.subtract(a).dot(normal) - width;
            for (Vec2d current : remaining) {
                double after = current.subtract(a).dot(normal) - width;
                if ((before < 0.0) != (after < 0.0)) {
                    clipped.add(previous.add(current.subtract(previous).multiply(before / (before - after))));
                }
                if (after >= 0.0) {
                    clipped.add(current);
                }
                previous = current;
                before = after;
            }
            remaining = clipped;
        }
        return remaining;
    }

    /**
     * Builds a union of edge strips. Inward strips meet on convex corners and use
     * bevels at reflex corners. Outward strips use the existing miter limit.
     */
    private static Area offsetBand(List<Vec2d> ring, double signedWidth) {
        boolean inward = signedWidth > 0;
        Path2D.Double strips = new Path2D.Double(Path2D.WIND_NON_ZERO);
        List<Vec2d> normals = new ArrayList<>(ring.size());
        for (int i = 0; i < ring.size(); i++) {
            Vec2d start = ring.get(i);
            Vec2d end = ring.get((i + 1) % ring.size());
            Vec2d direction = end.subtract(start);
            Vec2d normal = new Vec2d(-direction.y, direction.x).multiply(signedWidth / direction.length());
            normals.add(normal);
            // Keep all subpaths oriented CCW so overlap is unioned.
            appendPolygon(strips, inward
                ? List.of(start, end, end.add(normal), start.add(normal))
                : List.of(end, start, start.add(normal), end.add(normal)));
        }
        for (int i = 0; i < ring.size(); i++) {
            Vec2d incoming = normals.get((i + ring.size() - 1) % ring.size());
            Vec2d outgoing = normals.get(i);
            Vec2d vertex = ring.get(i);
            double turn = incoming.cross(outgoing);
            if (inward && turn < 0) {
                appendPolygon(strips, List.of(vertex, vertex.add(outgoing), vertex.add(incoming)));
            } else if (!inward && turn > 0) {
                double denominator = 1.0 + incoming.dot(outgoing) / (signedWidth * signedWidth);
                Vec2d miter = incoming.add(outgoing).multiply(1.0 / denominator);
                if (denominator > 0 && miter.length() <= -signedWidth * PolygonUtils.DEFAULT_MITER_LIMIT) {
                    appendPolygon(strips, List.of(vertex, vertex.add(incoming), vertex.add(miter), vertex.add(outgoing)));
                } else {
                    appendPolygon(strips, List.of(vertex, vertex.add(incoming), vertex.add(outgoing)));
                }
            }
        }
        return new Area(strips);
    }

    private static Path2D.Double pathOf(List<Vec2d> ring) {
        Path2D.Double path = new Path2D.Double();
        appendPolygon(path, ring);
        return path;
    }

    private static void appendPolygon(Path2D.Double path, List<Vec2d> points) {
        path.moveTo(points.getFirst().x, points.getFirst().y);
        for (int i = 1; i < points.size(); i++) {
            path.lineTo(points.get(i).x, points.get(i).y);
        }
        path.closePath();
    }

    private static void appendAreaContours(Area inset, List<List<Vec2d>> contours) {
        double[] coordinates = new double[2];
        List<Vec2d> ring = new ArrayList<>();
        for (PathIterator segments = inset.getPathIterator(null); !segments.isDone(); segments.next()) {
            if (segments.currentSegment(coordinates) == PathIterator.SEG_CLOSE) {
                if (ring.size() > 1 && ring.getFirst().distance(ring.getLast()) <= PolygonUtils.DEFAULT_EPSILON) {
                    ring.removeLast();
                }
                contours.add(PolygonNormalizer.normalizeOutline(ring));
                ring = new ArrayList<>();
            } else {
                ring.add(new Vec2d(coordinates[0], coordinates[1]));
            }
        }
    }

    static List<Vec2d> sanitizeClosedRing(List<Vec2d> centerline) {
        List<Vec2d> sanitized = OpenPolylineOffset.sanitizeOpenCenterline(centerline);
        if (sanitized.size() >= 2
                && sanitized.getFirst().distance(sanitized.getLast()) <= PolygonUtils.CLOSE_RING_EPSILON) {
            sanitized = new ArrayList<>(sanitized.subList(0, sanitized.size() - 1));
        }
        return PolygonNormalizer.removeDuplicateVertices(sanitized);
    }

    private static RoadCorridorGeometry empty(
            List<Vec2d> centerline,
            boolean closed,
            List<String> warnings) {
        List<Vec2d> copied = centerline == null
            ? List.of()
            : OpenPolylineOffset.sanitizeOpenCenterline(centerline);
        return new RoadCorridorGeometry(
            copied,
            List.of(),
            List.of(),
            List.of(),
            closed,
            warnings != null ? warnings : List.of());
    }
}
