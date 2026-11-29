package com.plot.plugin.road.pipeline.corridor;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.GeometryUtils;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.pipeline.geometry.PathSegment;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleToIntFunction;

/**
 * 尖角/回头弯：外侧条带与隧道衬砌按「当前断面」偏移时，可能落入邻段行车道包络。
 * 用点到折线各段中心线的距离判定是否占用了行车道。
 */
public final class NeighborCarriagewayClip {
    /** 体素对角/inset 余量：衬砌格心可能略偏入车行道。 */
    public static final double VOXEL_MARGIN = 0.55;

    private NeighborCarriagewayClip() {
    }

    /**
     * @param carriageHalf 行车道半宽（世界/画布同一单位，与点坐标一致）
     */
    public static boolean insideAnyCarriageway(
            Vec2d point,
            List<PathSegment> segments,
            double carriageHalf) {
        return insideAnyCarriageway(point, segments, carriageHalf, 0.0);
    }

    public static boolean insideAnyCarriageway(
            Vec2d point,
            List<PathSegment> segments,
            double carriageHalf,
            double margin) {
        if (point == null || segments == null || segments.isEmpty() || carriageHalf <= 0.0) {
            return false;
        }
        double limit = carriageHalf + Math.max(0.0, margin) - 1e-9;
        for (PathSegment segment : segments) {
            if (segment == null) {
                continue;
            }
            if (GeometryUtils.pointToSegmentDistance(point, segment.start, segment.end) < limit) {
                return true;
            }
        }
        return false;
    }

    /**
     * Signed half-extent carriageway test matching {@link LocalWidths} / integer lateral semantics.
     * Prefer this for uniform roads so even widths do not over-clip the narrow side.
     */
    public static boolean insideAnyCarriagewaySigned(
            Vec2d point,
            List<PathSegment> segments,
            int carriagewayWidth,
            double scale,
            double margin) {
        if (point == null || segments == null || segments.isEmpty() || carriagewayWidth <= 0) {
            return false;
        }
        double units = scale > 1e-9 ? scale : 1.0;
        double pad = Math.max(0.0, margin);
        for (PathSegment segment : segments) {
            if (segment == null || segment.distance <= 1e-9) {
                continue;
            }
            Vec2d delta = segment.end.subtract(segment.start);
            Vec2d offset = point.subtract(segment.start);
            double len2 = delta.lengthSquared();
            if (len2 < 1e-12) {
                continue;
            }
            double t = offset.dot(delta) / len2;
            if (t < -1e-9 || t > 1.0 + 1e-9) {
                continue;
            }
            t = Math.clamp(t, 0.0, 1.0);
            Vec2d along = delta.multiply(t);
            double distance = offset.subtract(along).length();
            boolean left = delta.cross(offset) >= 0.0;
            double half = left
                ? RoadDimensionUtils.halfExtentFromCenter(carriagewayWidth)
                : (0.5 - RoadDimensionUtils.minLateralOffset(carriagewayWidth));
            if (distance < half * units + pad - 1e-9) {
                return true;
            }
        }
        return false;
    }

    /** Precomputes the geometry-local origin of each projected neighbor segment. */
    static final class LocalWidths {
        private record Segment(Vec2d start, Vec2d delta, double length, double localStart) {}

        private final List<Segment> segments = new ArrayList<>();
        private final DoubleToIntFunction widthAtLocal;
        private final boolean chainForward;
        private final double scale;
        private final double maxHalfWidth;

        LocalWidths(List<PathSegment> path, boolean chainForward, double scale, int maxWidth,
                    DoubleToIntFunction widthAtLocal) {
            this.widthAtLocal = widthAtLocal;
            this.chainForward = chainForward;
            this.scale = scale;
            this.maxHalfWidth = RoadDimensionUtils.halfExtentFromCenter(maxWidth) * scale;
            double local = 0;
            for (PathSegment segment : path) {
                if (segment.distance > 1e-9) {
                    segments.add(new Segment(segment.start, segment.end.subtract(segment.start), segment.distance, local));
                }
                local += segment.distance;
            }
        }

        boolean contains(Vec2d point, Vec2d stampCenter, double margin) {
            for (Segment segment : segments) {
                Vec2d offset = point.subtract(segment.start());
                double t = offset.dot(segment.delta()) / (segment.length() * segment.length());
                if (t < -1e-9 || t > 1 + 1e-9) {
                    continue;
                }
                t = Math.clamp(t, 0, 1);
                Vec2d along = segment.delta().multiply(t);
                double distance = offset.subtract(along).length();
                if (distance >= maxHalfWidth + margin
                        || (stampCenter != null && segment.start().add(along).distance(stampCenter) <= 1e-8)) {
                    continue;
                }
                int width = widthAtLocal.applyAsInt(segment.localStart() + t * segment.length());
                boolean left = (segment.delta().cross(offset) >= 0.0) == chainForward;
                double half = left ? RoadDimensionUtils.halfExtentFromCenter(width)
                    : 0.5 - RoadDimensionUtils.minLateralOffset(width);
                if (distance < half * scale + margin - 1e-9) {
                    return true;
                }
            }
            return false;
        }
    }

    /** 仅检查邻接段（隧道采样环上更便宜）。 */
    public static boolean insideNeighborCarriageway(
            Vec2d point,
            PathSegment previous,
            PathSegment next,
            double carriageHalf) {
        return insideNeighborCarriageway(point, previous, next, carriageHalf, 0.0);
    }

    public static boolean insideNeighborCarriageway(
            Vec2d point,
            PathSegment previous,
            PathSegment next,
            double carriageHalf,
            double margin) {
        if (point == null || carriageHalf <= 0.0) {
            return false;
        }
        double limit = carriageHalf + Math.max(0.0, margin) - 1e-9;
        if (previous != null
                && GeometryUtils.pointToSegmentDistance(point, previous.start, previous.end) < limit) {
            return true;
        }
        if (next != null
                && GeometryUtils.pointToSegmentDistance(point, next.start, next.end) < limit) {
            return true;
        }
        return false;
    }
}
