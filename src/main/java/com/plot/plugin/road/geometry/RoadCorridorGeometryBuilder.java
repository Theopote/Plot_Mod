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

import java.util.ArrayList;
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
        if (centerline == null || centerline.size() < 2 || halfWidth <= 0.0) {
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
        if (centerline == null || centerline.size() < 2 || halfWidth <= 0.0) {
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
        double first = halfWidths.getFirst();
        boolean uniform = true;
        double minPositive = Math.max(first, 0.0);
        for (double halfWidth : halfWidths) {
            if (Math.abs(halfWidth - first) > 1e-6) {
                uniform = false;
            }
            if (halfWidth > 0.0) {
                minPositive = minPositive > 0.0 ? Math.min(minPositive, halfWidth) : halfWidth;
            }
        }
        if (uniform) {
            return buildForOverlay(centerline, first, closed);
        }
        if (minPositive <= 0.0) {
            return empty(centerline, closed, List.of());
        }
        if (closed) {
            return buildVariableClosed(centerline, halfWidths);
        }
        return buildVariableOpen(centerline, halfWidths, false);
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
        if (left.points().size() < 2 || right.points().size() < 2) {
            return empty(centerline, closed, List.of());
        }
        List<String> warnings = new ArrayList<>();
        warnings.addAll(left.warnings());
        warnings.addAll(right.warnings());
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
            warnings);
    }

    /**
     * Variable-width closed corridor: periodic left/right offsets become outer/inner rings.
     */
    private static RoadCorridorGeometry buildVariableClosed(
            List<Vec2d> centerline,
            List<Double> halfWidths) {
        List<Vec2d> ring = sanitizeClosedRing(centerline);
        if (ring.size() < 3) {
            return empty(centerline, true, List.of("degenerate_closed_ring"));
        }
        List<Double> ringHalfWidths = alignHalfWidthsToRing(centerline, halfWidths, ring);
        if (ringHalfWidths.size() != ring.size()) {
            return empty(ring, true, List.of("variable_closed_width_mismatch"));
        }
        List<Double> leftDistances = new ArrayList<>(ringHalfWidths.size());
        List<Double> rightDistances = new ArrayList<>(ringHalfWidths.size());
        for (double halfWidth : ringHalfWidths) {
            double safe = Math.max(0.0, halfWidth);
            leftDistances.add(safe);
            rightDistances.add(-safe);
        }
        OpenPolylineOffset.OffsetResult left =
            OpenPolylineOffset.offsetVariableClosed(ring, leftDistances);
        OpenPolylineOffset.OffsetResult right =
            OpenPolylineOffset.offsetVariableClosed(ring, rightDistances);
        List<String> warnings = new ArrayList<>();
        warnings.addAll(left.warnings());
        warnings.addAll(right.warnings());

        List<Vec2d> outer = PolygonNormalizer.removeDuplicateVertices(left.points());
        List<Vec2d> inner = PolygonNormalizer.removeDuplicateVertices(right.points());
        if (outer.size() < 3) {
            warnings.add("closed_offset_failed");
            return empty(ring, true, warnings);
        }
        if (PolygonValidator.hasSelfIntersection(outer)) {
            warnings.add("fill_self_intersection");
            return empty(ring, true, warnings);
        }
        if (inner.size() < 3
                || PolygonValidator.hasSelfIntersection(inner)
                || !holeInsideOuter(outer, inner)) {
            warnings.add("inner_hole_collapsed");
            return new RoadCorridorGeometry(
                ring, outer, List.of(), List.of(outer), true, warnings);
        }
        return new RoadCorridorGeometry(
            ring, outer, inner, List.of(outer, inner), true, warnings);
    }

    private static List<Double> alignHalfWidthsToRing(
            List<Vec2d> centerline,
            List<Double> halfWidths,
            List<Vec2d> ring) {
        if (centerline.size() == ring.size() && halfWidths.size() == ring.size()) {
            return List.copyOf(halfWidths);
        }
        // Drop duplicated closing vertex width when present on input.
        if (centerline.size() == ring.size() + 1 && halfWidths.size() == centerline.size()) {
            return List.copyOf(halfWidths.subList(0, ring.size()));
        }
        if (halfWidths.size() >= ring.size()) {
            return List.copyOf(halfWidths.subList(0, ring.size()));
        }
        return List.of();
    }

    private static boolean holeInsideOuter(List<Vec2d> outer, List<Vec2d> inner) {
        if (outer == null || inner == null || outer.size() < 3 || inner.size() < 3) {
            return false;
        }
        double sampleX = 0;
        double sampleY = 0;
        for (Vec2d p : inner) {
            sampleX += p.x;
            sampleY += p.y;
        }
        sampleX /= inner.size();
        sampleY /= inner.size();
        return PolygonBoolean.contains(outer, new Vec2d(sampleX, sampleY))
            && PolygonUtils.absoluteArea(outer) > PolygonUtils.absoluteArea(inner);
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

    /** Convert corridor fill to a RegionGeometry (outer + optional hole). */
    public static RegionGeometry toRegionGeometry(RoadCorridorGeometry geometry) {
        if (geometry == null || geometry.primaryFillContour().size() < 3) {
            return RegionGeometry.empty();
        }
        if (geometry.warnings().contains("fill_self_intersection")) {
            return RegionGeometry.empty();
        }
        if (geometry.closed() && geometry.innerHole().size() >= 3) {
            return RegionGeometry.of(geometry.outerContour(), List.of(geometry.innerHole()));
        }
        return RegionGeometry.of(geometry.primaryFillContour());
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
            warnings);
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
        if (ring.size() < 3) {
            return empty(centerline, true, List.of("degenerate_closed_ring"));
        }

        List<String> warnings = new ArrayList<>();
        PolygonOffset.OffsetResult outerResult = PolygonOffset.offsetOutward(ring, halfWidth);
        PolygonOffset.OffsetResult innerResult = PolygonOffset.offsetInward(ring, halfWidth);
        warnings.addAll(outerResult.warnings());
        warnings.addAll(innerResult.warnings());

        List<Vec2d> outer = outerResult.pointsOrEmpty();
        List<Vec2d> inner = innerResult.pointsOrEmpty();
        if (outer.size() < 3 || !outerResult.success()) {
            warnings.add("closed_offset_failed");
            return empty(ring, true, warnings);
        }
        // Shrink semantics: when half-width meets/exceeds approximate inradius, the hole
        // cannot exist even if the offset algorithm still emits a polygon.
        double ringArea = PolygonUtils.absoluteArea(ring);
        double ringPerimeter = polygonPerimeter(ring);
        double approxInradius = ringPerimeter > PolygonUtils.DEFAULT_EPSILON
            ? (2.0 * ringArea) / ringPerimeter
            : 0.0;
        boolean innerCollapsed = inner.size() < 3
            || !innerResult.success()
            || halfWidth >= approxInradius - 1e-6
            || PolygonValidator.hasSelfIntersection(inner)
            || !holeInsideOuter(outer, inner)
            || PolygonUtils.absoluteArea(inner) <= PolygonUtils.DEFAULT_EPSILON;
        if (innerCollapsed) {
            // Natural collapse of the inner hole — keep solid outer corridor.
            warnings.add("inner_hole_collapsed");
            return new RoadCorridorGeometry(
                ring,
                outer,
                List.of(),
                List.of(outer),
                true,
                warnings);
        }

        return new RoadCorridorGeometry(
            ring,
            outer,
            inner,
            List.of(outer, inner),
            true,
            warnings);
    }

    private static double polygonPerimeter(List<Vec2d> ring) {
        if (ring == null || ring.size() < 2) {
            return 0.0;
        }
        double sum = 0.0;
        for (int i = 0; i < ring.size(); i++) {
            Vec2d a = ring.get(i);
            Vec2d b = ring.get((i + 1) % ring.size());
            sum += a.distance(b);
        }
        return sum;
    }

    static List<Vec2d> sanitizeClosedRing(List<Vec2d> centerline) {
        List<Vec2d> sanitized = OpenPolylineOffset.sanitizeOpenCenterline(centerline);
        if (sanitized.size() >= 2
                && RoadGeometryUtils.pointsNear(
                    sanitized.getFirst(),
                    sanitized.getLast(),
                    RoadNetworkBuilder.NODE_TOLERANCE)) {
            sanitized = new ArrayList<>(sanitized.subList(0, sanitized.size() - 1));
        }
        return PolygonNormalizer.removeDuplicateVertices(sanitized);
    }

    private static RoadCorridorGeometry empty(List<Vec2d> centerline, boolean closed) {
        return empty(centerline, closed, List.of());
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
