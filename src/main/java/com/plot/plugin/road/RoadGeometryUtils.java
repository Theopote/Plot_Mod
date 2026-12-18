package com.plot.plugin.road;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.shapes.AnnotationShape;
import com.plot.core.geometry.shapes.ArcShape;
import com.plot.core.geometry.shapes.BezierCurveShape;
import com.plot.core.geometry.shapes.CableShape;
import com.plot.core.geometry.shapes.CircleShape;
import com.plot.core.geometry.shapes.EllipseShape;
import com.plot.core.geometry.shapes.EllipticalArcShape;
import com.plot.core.geometry.shapes.FreeDrawPath;
import com.plot.core.geometry.shapes.LineShape;
import com.plot.core.geometry.shapes.Polygon;
import com.plot.core.geometry.shapes.PolylineShape;
import com.plot.core.geometry.shapes.RectangleShape;
import com.plot.core.geometry.shapes.SineCurveShape;
import com.plot.core.geometry.shapes.SpiralShape;
import com.plot.core.geometry.shapes.TextShape;
import com.plot.core.model.Shape;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.WorldProjectionSnapshot;
import com.plot.core.geometry.WorldProjectionMath;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 道路几何工具（与 Shape / RoadGenerator 解耦的纯几何运算）
 */
public final class RoadGeometryUtils {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/RoadGeometry");

    /**
     * 认领样条时中心线简化容差（格）。越大点越少、曲线越“折”；
     * 生成阶段仍会按 pathSampleDistance 再细分，此处只减少路网存储/示意图上的冗余顶点。
     */
    public static final double ROAD_CENTERLINE_SIMPLIFY_EPSILON = 0.35;

    private RoadGeometryUtils() {
    }

    /**
     * 是否可作为道路中心线认领。
     * 支持折线/样条/圆/椭圆/弧/矩形/多边形/螺旋/正弦/悬链等几何轮廓；
     * 排除文字、标注等非路径对象。
     */
    public static boolean isAdoptablePath(Shape shape) {
        if (shape == null || isNonPathShape(shape)) {
            return false;
        }
        // 已知路径类型：直接认可（避免每帧对螺旋等做完整离散）
        if (isKnownPathType(shape)) {
            return true;
        }
        // 未知类型：尝试离散点列
        try {
            return extractShapePoints(shape).size() >= 2;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isNonPathShape(Shape shape) {
        return shape instanceof TextShape || shape instanceof AnnotationShape;
    }

    private static boolean isKnownPathType(Shape shape) {
        return shape instanceof PolylineShape
            || shape instanceof FreeDrawPath
            || shape instanceof BezierCurveShape
            || shape instanceof LineShape
            || shape instanceof CircleShape
            || shape instanceof EllipseShape
            || shape instanceof EllipticalArcShape
            || shape instanceof ArcShape
            || shape instanceof RectangleShape
            || shape instanceof Polygon
            || shape instanceof SpiralShape
            || shape instanceof SineCurveShape
            || shape instanceof CableShape;
    }

    public static List<Shape> findAdoptablePaths(List<Shape> shapes) {
        if (shapes == null || shapes.isEmpty()) {
            return List.of();
        }
        List<Shape> paths = new ArrayList<>();
        for (Shape shape : shapes) {
            if (isAdoptablePath(shape)) {
                paths.add(shape);
            }
        }
        return paths;
    }

    /**
     * 从任意可认领图形提取道路中心线折点（统一为折线，闭合形状首尾重合）。
     */
    public static List<Vec2d> extractShapePoints(Shape shape) {
        if (shape == null || isNonPathShape(shape)) {
            return List.of();
        }

        // 贝塞尔：密采样 + RDP 简化（控制点序列不能当中心线）
        switch (shape) {
            case BezierCurveShape bezier -> {
                List<Vec2d> sampled = sampleBezierCurve(bezier);
                return bezier.isClosed() ? ensureClosed(sampled) : sampled;
            }


            // 折线 / 自由绘：原样取点（自由绘已在绘制时简化）
            case PolylineShape polyline -> {
                List<Vec2d> points = copyAndSanitizePoints(polyline.getPoints());
                return polyline.isClosed() ? ensureClosed(points) : points;
            }
            case FreeDrawPath ignored -> {
                return copyAndSanitizePoints(shape.getPoints());
            }


            // 直线：两端点即可
            case LineShape ignored -> {
                return copyAndSanitizePoints(shape.getPoints());
            }
            default -> {
            }
        }

        // 曲线 / 闭合轮廓：用 getPoints() 离散后适度简化，避免路网顶点过密
        if (shape instanceof CircleShape
            || shape instanceof EllipseShape
            || shape instanceof EllipticalArcShape
            || shape instanceof ArcShape
            || shape instanceof SpiralShape
            || shape instanceof SineCurveShape
            || shape instanceof CableShape
            || shape instanceof RectangleShape
            || shape instanceof Polygon) {
            List<Vec2d> dense = shape.getPoints();
            List<Vec2d> sanitized = copyAndSanitizePoints(dense);
            if (sanitized.size() < 2) {
                return sanitized;
            }
            boolean closed = isClosedRoadShape(shape);
            // 矩形/多边形顶点少，不必强行简化；圆/螺旋等密采样再 RDP
            if (sanitized.size() <= 8) {
                return closed ? ensureClosed(sanitized) : sanitized;
            }
            List<Vec2d> simplified = simplifyPolyline(
                closed ? ensureClosed(sanitized) : sanitized,
                ROAD_CENTERLINE_SIMPLIFY_EPSILON);
            return closed ? ensureClosed(simplified) : simplified;
        }

        // 其它未知 Shape：尽量用 getPoints()，失败再回退端点
        try {
            List<Vec2d> points = copyAndSanitizePoints(shape.getPoints());
            if (points.size() >= 2) {
                return points.size() > 8
                    ? simplifyPolyline(points, ROAD_CENTERLINE_SIMPLIFY_EPSILON)
                    : points;
            }
        } catch (Exception e) {
            LOGGER.debug("未知 Shape 取点失败，回退端点: {} ({})", shape.getClass().getSimpleName(), e.toString());
        }
        List<Vec2d> endpoints = shape.getEndpoints();
        return endpoints != null ? copyAndSanitizePoints(endpoints) : List.of();
    }

    private static boolean isClosedRoadShape(Shape shape) {
        if (shape instanceof Polygon polygon) {
            return polygon.isClosed();
        }
        return shape instanceof CircleShape
            || shape instanceof EllipseShape
            || shape instanceof RectangleShape;
    }

    /** Returns a copied point list whose final point explicitly closes back to the first. */
    static List<Vec2d> ensureClosed(List<Vec2d> points) {
        if (points == null || points.isEmpty()) {
            return List.of();
        }
        List<Vec2d> result = new ArrayList<>(points.size() + 1);
        for (Vec2d point : points) {
            if (point != null) result.add(point.copy());
        }
        if (result.size() >= 2
                && !pointsNear(result.getFirst(), result.getLast(), 1e-6)) {
            result.add(result.getFirst().copy());
        }
        return result;
    }

    /**
     * 拷贝点列并去掉连续重复点；闭合轮廓若首尾几乎重合则保留闭合。
     */
    public static List<Vec2d> copyAndSanitizePoints(List<Vec2d> source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        List<Vec2d> result = new ArrayList<>(source.size());
        Vec2d prev = null;
        for (Vec2d point : source) {
            if (point == null) {
                continue;
            }
            if (pointsNear(prev, point, 1e-9)) {
                continue;
            }
            Vec2d copy = point.copy();
            result.add(copy);
            prev = copy;
        }
        // 闭合：原序列首尾重合但被去重删掉了末点时，补回闭合点
        if (result.size() >= 2 && source.size() >= 2) {
            Vec2d firstSrc = source.getFirst();
            Vec2d lastSrc = source.getLast();
            if (lastSrc != null
                    && pointsNear(firstSrc, lastSrc, 1e-6)
                    && !pointsNear(result.getFirst(), result.getLast(), 1e-6)) {
                result.add(result.getFirst().copy());
            }
        }
        return result;
    }

    /**
     * 将样条离散为道路中心线折点。
     * <p>
     * 路网数据模型只存折线中心线（不存贝塞尔控制点），因此认领时必须离散。
     * 画布侧 {@link BezierCurveShape#getCurvePoints()} 为渲染用密采样（每段可达 8–64 点），
     * 直接入库会让示意图看起来像“一条曲线被切成很多小段”。此处先密采样保证贴合曲线，
     * 再 RDP 简化 + 最大间距补点，使拓扑上仍是<strong>一条边</strong>，顶点数量适合道路用途。
     */
    public static List<Vec2d> sampleBezierCurve(BezierCurveShape curve) {
        if (curve == null) {
            return List.of();
        }
        List<Vec2d> dense = curve.getCurvePoints();
        if (dense.size() < 2) {
            return new ArrayList<>(dense);
        }
        // 只简化、不再二次密化：生成道路时 RoadGenerator.samplePath 会按配置间距细分
        return simplifyPolyline(dense, ROAD_CENTERLINE_SIMPLIFY_EPSILON);
    }

    /**
     * Douglas–Peucker 折线简化：保留端点，去掉偏离弦不超过 {@code epsilon} 的中间点。
     */
    public static List<Vec2d> simplifyPolyline(List<Vec2d> points, double epsilon) {
        if (points == null || points.size() < 3 || epsilon <= 0) {
            return points == null ? List.of() : new ArrayList<>(points);
        }
        boolean[] keep = new boolean[points.size()];
        keep[0] = true;
        keep[points.size() - 1] = true;
        simplifyPolylineRecursive(points, 0, points.size() - 1, epsilon, keep);
        List<Vec2d> result = new ArrayList<>();
        for (int i = 0; i < points.size(); i++) {
            if (keep[i]) {
                result.add(points.get(i).copy());
            }
        }
        return result;
    }

    private static void simplifyPolylineRecursive(
            List<Vec2d> points, int start, int end, double epsilon, boolean[] keep) {
        if (end <= start + 1) {
            return;
        }
        Vec2d a = points.get(start);
        Vec2d b = points.get(end);
        double maxDist = -1;
        int maxIndex = -1;
        for (int i = start + 1; i < end; i++) {
            double dist = pointToSegmentDistance(points.get(i), a, b);
            if (dist > maxDist) {
                maxDist = dist;
                maxIndex = i;
            }
        }
        if (maxDist > epsilon && maxIndex >= 0) {
            keep[maxIndex] = true;
            simplifyPolylineRecursive(points, start, maxIndex, epsilon, keep);
            simplifyPolylineRecursive(points, maxIndex, end, epsilon, keep);
        }
    }

    private static double pointToSegmentDistance(Vec2d p, Vec2d a, Vec2d b) {
        double dx = b.x - a.x;
        double dy = b.y - a.y;
        double lenSq = dx * dx + dy * dy;
        if (lenSq < 1e-18) {
            return p.distance(a);
        }
        double t = ((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq;
        t = Math.clamp(t, 0.0, 1.0);
        double projX = a.x + t * dx;
        double projY = a.y + t * dy;
        double ex = p.x - projX;
        double ey = p.y - projY;
        return Math.sqrt(ex * ex + ey * ey);
    }

    public static double calculatePathLength(List<Vec2d> points) {
        if (points == null || points.size() < 2) {
            return 0.0;
        }
        double total = 0.0;
        for (int i = 0; i < points.size() - 1; i++) {
            total += points.get(i).distance(points.get(i + 1));
        }
        return total;
    }

    /** 投影到 Minecraft XZ 后的路径总长度（blocks），与视图范围相关。 */
    public static double calculateWorldPathLength(ICoordinateService coordinates, List<Vec2d> points) {
        return WorldProjectionMath.pathWorldLength(coordinates, points);
    }

    public static double calculateWorldPathLength(ICoordinateService coordinates, Shape shape) {
        return calculateWorldPathLength(coordinates, extractShapePoints(shape));
    }

    /**
     * 沿路径按弧长等间距采样
     */
    public static List<Vec2d> sampleAlongPath(List<Vec2d> pathPoints, double spacing, double skipNearEndsDistance) {
        List<Vec2d> result = new ArrayList<>();
        if (pathPoints == null || pathPoints.size() < 2 || spacing <= 0) {
            return result;
        }

        double totalLength = calculatePathLength(pathPoints);
        if (totalLength <= 2 * skipNearEndsDistance) {
            return result;
        }

        double distance = skipNearEndsDistance;
        while (distance <= totalLength - skipNearEndsDistance) {
            Vec2d point = pointAtDistance(pathPoints, distance);
            if (point != null) {
                result.add(point);
            }
            distance += spacing;
        }
        return result;
    }

    public static Vec2d pointAtDistance(List<Vec2d> points, double targetDistance) {
        if (points == null || points.isEmpty()) {
            return null;
        }
        if (targetDistance <= 0) {
            return points.getFirst().copy();
        }

        double accumulated = 0.0;
        for (int i = 0; i < points.size() - 1; i++) {
            Vec2d start = points.get(i);
            Vec2d end = points.get(i + 1);
            double segmentLength = start.distance(end);
            if (segmentLength < 1e-9) {
                continue;
            }
            if (accumulated + segmentLength >= targetDistance) {
                double t = (targetDistance - accumulated) / segmentLength;
                return start.lerp(end, t);
            }
            accumulated += segmentLength;
        }
        return points.getLast().copy();
    }

    /**
     * Exact arc-length clip of a polyline: precise start, all interior original vertices,
     * and precise end. Does not resample at a fixed spacing.
     */
    public static List<Vec2d> clipPolylineByArcLength(
            List<Vec2d> points,
            double startDistance,
            double endDistance) {
        if (points == null || points.isEmpty()) {
            return List.of();
        }
        if (points.size() == 1) {
            return List.of(points.getFirst().copy());
        }
        if (!Double.isFinite(startDistance) || !Double.isFinite(endDistance)) {
            return List.of();
        }
        double lo = Math.min(startDistance, endDistance);
        double hi = Math.max(startDistance, endDistance);
        double total = calculatePathLength(points);
        if (total <= 1e-12) {
            return List.of(points.getFirst().copy());
        }
        lo = Math.clamp(lo, 0.0, total);
        hi = Math.clamp(hi, 0.0, total);
        if (hi - lo <= 1e-12) {
            Vec2d single = pointAtDistance(points, lo);
            return single != null ? List.of(single) : List.of();
        }

        final double vertexEpsilon = 1e-9;
        List<Vec2d> clipped = new ArrayList<>();
        Vec2d startPoint = pointAtDistance(points, lo);
        if (startPoint != null) {
            clipped.add(startPoint);
        }

        double accumulated = 0.0;
        for (int i = 1; i < points.size(); i++) {
            Vec2d prev = points.get(i - 1);
            Vec2d curr = points.get(i);
            double segmentLength = prev.distance(curr);
            accumulated += segmentLength;
            if (accumulated <= lo + vertexEpsilon || accumulated >= hi - vertexEpsilon) {
                continue;
            }
            if (clipped.isEmpty() || clipped.getLast().distance(curr) > vertexEpsilon) {
                clipped.add(curr.copy());
            }
        }

        Vec2d endPoint = pointAtDistance(points, hi);
        if (endPoint != null
                && (clipped.isEmpty() || clipped.getLast().distance(endPoint) > vertexEpsilon)) {
            clipped.add(endPoint);
        }
        return List.copyOf(clipped);
    }

    /** Axis-aligned bounds of a polyline in plan XZ; empty when fewer than one point. */
    public static double[] polylineAabb(List<Vec2d> points) {
        if (points == null || points.isEmpty()) {
            return null;
        }
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (Vec2d point : points) {
            if (point == null) {
                continue;
            }
            minX = Math.min(minX, point.x);
            minY = Math.min(minY, point.y);
            maxX = Math.max(maxX, point.x);
            maxY = Math.max(maxY, point.y);
        }
        if (!Double.isFinite(minX)) {
            return null;
        }
        return new double[]{minX, minY, maxX, maxY};
    }

    public static boolean aabbOverlap(double[] a, double[] b, double pad) {
        if (a == null || b == null || a.length < 4 || b.length < 4) {
            return false;
        }
        double p = Math.max(0.0, pad);
        return a[0] <= b[2] + p
            && a[2] >= b[0] - p
            && a[1] <= b[3] + p
            && a[3] >= b[1] - p;
    }

    /**
     * 在折线上按弧长插入顶点（不拆分拓扑边）。距端点过近时返回 empty。
     */
    public static java.util.Optional<List<Vec2d>> insertVertexAtDistance(
            List<Vec2d> points,
            double targetDistance,
            double endpointClearance) {
        if (points == null || points.size() < 2) {
            return java.util.Optional.empty();
        }
        double totalLength = calculatePathLength(points);
        if (targetDistance <= endpointClearance
                || targetDistance >= totalLength - endpointClearance) {
            return java.util.Optional.empty();
        }

        double accumulated = 0.0;
        for (int i = 0; i < points.size() - 1; i++) {
            Vec2d start = points.get(i);
            Vec2d end = points.get(i + 1);
            double segmentLength = start.distance(end);
            if (segmentLength < 1e-9) {
                continue;
            }
            if (accumulated + segmentLength >= targetDistance) {
                double t = (targetDistance - accumulated) / segmentLength;
                Vec2d insertPoint = start.lerp(end, t);
                List<Vec2d> result = new ArrayList<>();
                for (int j = 0; j <= i; j++) {
                    result.add(points.get(j).copy());
                }
                result.add(insertPoint);
                for (int j = i + 1; j < points.size(); j++) {
                    result.add(points.get(j).copy());
                }
                return java.util.Optional.of(result);
            }
            accumulated += segmentLength;
        }
        return java.util.Optional.empty();
    }

    /**
     * 求点到折线的最近弧长位置。
     */
    public static double distanceAlongPolyline(List<Vec2d> points, Vec2d query) {
        if (points == null || points.size() < 2 || query == null) {
            return -1.0;
        }
        double bestDistance = -1.0;
        double bestOffset = -1.0;
        double accumulated = 0.0;
        for (int i = 0; i < points.size() - 1; i++) {
            Vec2d start = points.get(i);
            Vec2d end = points.get(i + 1);
            Vec2d projected = projectPointOnSegment(start, end, query);
            double segmentDistance = projected.distance(query);
            if (bestDistance < 0.0 || segmentDistance < bestDistance) {
                bestDistance = segmentDistance;
                bestOffset = accumulated + start.distance(projected);
            }
            accumulated += start.distance(end);
        }
        return bestOffset;
    }

    /**
     * 按归一化弧长（0~1）在折线上插值取点
     */
    public static Vec2d interpolatePolylineByNormalizedDistance(List<Vec2d> polyline, double normalizedDistance) {
        if (polyline == null || polyline.isEmpty()) {
            return new Vec2d(0, 0);
        }
        if (polyline.size() == 1) {
            return polyline.getFirst().copy();
        }
        double clamped = Math.clamp(normalizedDistance, 0.0, 1.0);
        double totalLength = calculatePathLength(polyline);
        if (totalLength <= 1e-9) {
            return polyline.getFirst().copy();
        }
        Vec2d point = pointAtDistance(polyline, clamped * totalLength);
        return point != null ? point : polyline.getLast().copy();
    }

    /**
     * 在折线上找到距给定点最近的索引位置（用于打断）
     */
    public static int findNearestSegmentIndex(List<Vec2d> points, Vec2d target) {
        if (points == null || points.size() < 2 || target == null) {
            return -1;
        }

        int bestIndex = 0;
        double bestDistance = Double.MAX_VALUE;
        for (int i = 0; i < points.size() - 1; i++) {
            Vec2d start = points.get(i);
            Vec2d end = points.get(i + 1);
            Vec2d projected = projectPointOnSegment(start, end, target);
            double distance = projected.distance(target);
            if (distance < bestDistance) {
                bestDistance = distance;
                bestIndex = i;
            }
        }
        return bestIndex;
    }

    /**
     * 路径切向量的左法向（单位向量，用于横断面采样）
     */
    public static Vec2d leftNormal(Vec2d direction) {
        return com.plot.core.geometry.WorldCoordinateUtils.leftNormal(direction);
    }

    /**
     * 横断面采样偏移量（沿法向，单位：米/格），覆盖 [-halfWidth, +halfWidth]
     */
    public static List<Integer> crossSectionSampleOffsets(double halfWidth) {
        if (halfWidth <= 0) {
            return List.of(0);
        }

        LinkedHashSet<Integer> offsets = new LinkedHashSet<>();
        offsets.add(0);
        offsets.add((int) Math.round(-halfWidth));
        offsets.add((int) Math.round(halfWidth));
        int min = (int) Math.floor(-halfWidth);
        int max = (int) Math.ceil(halfWidth);
        for (int offset = min; offset <= max; offset++) {
            offsets.add(offset);
        }
        return new ArrayList<>(offsets);
    }

    public static Vec2d projectPointOnSegment(Vec2d start, Vec2d end, Vec2d point) {
        Vec2d direction = end.subtract(start);
        double lengthSquared = direction.lengthSquared();
        if (lengthSquared < 1e-12) {
            return start.copy();
        }
        double t = Math.clamp(point.subtract(start).dot(direction) / lengthSquared, 0.0, 1.0);
        return start.lerp(end, t);
    }

    public static List<List<Vec2d>> splitPolylineAt(List<Vec2d> points, Vec2d splitPoint, double tolerance) {
        if (points == null || points.size() < 2 || splitPoint == null) {
            return singlePart(points);
        }

        if (splitPoint.distance(points.getFirst()) <= tolerance) {
            return singlePart(points);
        }
        if (splitPoint.distance(points.getLast()) <= tolerance) {
            return singlePart(points);
        }

        int segmentIndex = findNearestSegmentIndex(points, splitPoint);
        if (segmentIndex < 0) {
            return singlePart(points);
        }
        return splitPolylineAtSegment(points, segmentIndex, splitPoint);
    }

    /**
     * 在指定线段上分割折线，允许切点与首尾重合（用于同一点多次经过的路径）。
     */
    public static List<List<Vec2d>> splitPolylineAtSegment(
            List<Vec2d> points,
            int segmentIndex,
            Vec2d splitPoint) {
        if (points == null || points.size() < 2 || splitPoint == null) {
            return singlePart(points);
        }
        if (segmentIndex < 0 || segmentIndex >= points.size() - 1) {
            return singlePart(points);
        }

        Vec2d projected = projectPointOnSegment(
            points.get(segmentIndex),
            points.get(segmentIndex + 1),
            splitPoint
        );

        List<Vec2d> firstPart = new ArrayList<>();
        for (int i = 0; i <= segmentIndex; i++) {
            firstPart.add(points.get(i).copy());
        }
        firstPart.add(projected);

        List<Vec2d> secondPart = new ArrayList<>();
        secondPart.add(projected);
        for (int i = segmentIndex + 1; i < points.size(); i++) {
            secondPart.add(points.get(i).copy());
        }

        List<List<Vec2d>> parts = new ArrayList<>(2);
        parts.add(firstPart);
        parts.add(secondPart);
        return parts;
    }

    private static List<List<Vec2d>> singlePart(List<Vec2d> points) {
        List<List<Vec2d>> parts = new ArrayList<>(1);
        parts.add(copyPoints(points));
        return parts;
    }

    public static boolean pointsNear(Vec2d a, Vec2d b, double tolerance) {
        return a != null && b != null && a.distance(b) <= tolerance;
    }

    /**
     * 将可认领路径展开为认领列表：每个可认领 Shape 片段对应一条独立折线（1 Shape = 1 Road）。
     * 不再按端点邻近合并简单链；拓扑连接仅通过显式 Connect 或 reconcile 产生。
     */
    public static List<List<Vec2d>> groupConnectedPathsForAdoption(List<Shape> shapes) {
        return groupConnectedPathsForAdoption(shapes, RoadNetworkBuilder.NODE_TOLERANCE);
    }

    public static List<List<Vec2d>> groupConnectedPathsForAdoption(List<Shape> shapes, double tolerance) {
        List<PathFragment> fragments = buildAdoptableFragments(shapes);
        if (fragments.isEmpty()) {
            return List.of();
        }
        List<List<Vec2d>> groups = new ArrayList<>(fragments.size());
        for (PathFragment fragment : fragments) {
            groups.add(copyPoints(fragment.points));
        }
        return groups;
    }

    private record PathFragment(List<Vec2d> points) {
    }

    private static List<PathFragment> buildAdoptableFragments(List<Shape> shapes) {
        List<PathFragment> fragments = new ArrayList<>();
        if (shapes == null) {
            return fragments;
        }
        for (Shape shape : shapes) {
            if (!isAdoptablePath(shape)) {
                continue;
            }
            List<Vec2d> points = extractShapePoints(shape);
            if (points.size() < 2) {
                continue;
            }
            fragments.add(new PathFragment(points));
        }
        return fragments;
    }

    /**
     * 从折线某一端出发，沿弧长前进指定距离
     */
    public static Vec2d pointAlongPolylineFrom(Vec2d from, List<Vec2d> points, double maxDistance) {
        if (from == null || points == null || points.size() < 2 || maxDistance <= 0) {
            return from != null ? from.copy() : new Vec2d(0, 0);
        }

        double accumulated = 0.0;
        for (int i = 0; i < points.size() - 1; i++) {
            Vec2d a = points.get(i);
            Vec2d b = points.get(i + 1);
            double segLen = a.distance(b);
            if (segLen < 1e-9) {
                continue;
            }
            if (accumulated + segLen >= maxDistance) {
                double t = (maxDistance - accumulated) / segLen;
                return a.lerp(b, t);
            }
            accumulated += segLen;
        }
        return points.getLast().copy();
    }

    public static boolean pointInPolygon(Vec2d point, List<Vec2d> polygon) {
        if (point == null || polygon == null || polygon.size() < 3) {
            return false;
        }

        boolean inside = false;
        for (int i = 0, j = polygon.size() - 1; i < polygon.size(); j = i++) {
            Vec2d pi = polygon.get(i);
            Vec2d pj = polygon.get(j);
            boolean intersect = ((pi.y > point.y) != (pj.y > point.y))
                && (point.x < (pj.x - pi.x) * (point.y - pi.y) / (pj.y - pi.y + 1e-9) + pi.x);
            if (intersect) {
                inside = !inside;
            }
        }
        return inside;
    }

    /**
     * 按 Minecraft 世界方块格扫描多边形：顶点投影到世界 XZ，对整数格做点在多边形内测试，
     * 再反变换成可 round-trip 到该格的画布点（供 solids.planPoint / canvasToBlockXZ 使用）。
     * 投影不可用时回退为画布整数格扫描。
     */
    public static List<Vec2d> collectWorldCellPlanPoints(
            List<Vec2d> canvasPolygon,
            ICoordinateService transformer) {
        if (canvasPolygon == null || canvasPolygon.size() < 3) {
            return List.of();
        }
        if (transformer == null) {
            return collectIntegerCanvasCells(canvasPolygon);
        }
        WorldProjectionSnapshot snapshot = transformer.captureProjection();
        if (snapshot == null || !snapshot.isValid()) {
            throw new CellScanException("World projection snapshot unavailable or invalid", null);
        }
        try {
            List<Vec2d> worldPolygon = new ArrayList<>(canvasPolygon.size());
            double minX = Double.POSITIVE_INFINITY;
            double minZ = Double.POSITIVE_INFINITY;
            double maxX = Double.NEGATIVE_INFINITY;
            double maxZ = Double.NEGATIVE_INFINITY;
            for (Vec2d canvas : canvasPolygon) {
                if (canvas == null) {
                    continue;
                }
                Vec2d world = snapshot.toWorld(canvas);
                worldPolygon.add(world);
                minX = Math.min(minX, world.x);
                minZ = Math.min(minZ, world.y);
                maxX = Math.max(maxX, world.x);
                maxZ = Math.max(maxZ, world.y);
            }
            if (worldPolygon.size() < 3) {
                throw new CellScanException("Projected world polygon has fewer than 3 vertices", null);
            }
            int minWx = (int) Math.floor(minX);
            int maxWx = (int) Math.ceil(maxX);
            int minWz = (int) Math.floor(minZ);
            int maxWz = (int) Math.ceil(maxZ);
            long spanX = (long) maxWx - minWx + 1L;
            long spanZ = (long) maxWz - minWz + 1L;
            checkCellBudget(spanX, spanZ, maxWx, maxWz);
            List<Vec2d> planPoints = new ArrayList<>();
            for (int wx = minWx; wx <= maxWx; wx++) {
                for (int wz = minWz; wz <= maxWz; wz++) {
                    if (!pointInPolygon(new Vec2d(wx, wz), worldPolygon)) {
                        continue;
                    }
                    planPoints.add(snapshot.toCanvas(new Vec2d(wx, wz)));
                }
            }
            return planPoints;
        } catch (CellScanException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new CellScanException("World projection failed", ex);
        }
    }

    static final class CellScanException extends IllegalArgumentException {
        CellScanException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static void checkCellBudget(long width, long height, int maxX, int maxZ) {
        if (width <= 0 || height <= 0 || width > 200_000L / height
                || maxX == Integer.MAX_VALUE || maxZ == Integer.MAX_VALUE) {
            throw new CellScanException("Junction scan exceeds cell budget: " + width + " x " + height, null);
        }
    }

    private static List<Vec2d> collectIntegerCanvasCells(List<Vec2d> polygon) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (Vec2d point : polygon) {
            if (point == null) {
                continue;
            }
            minX = Math.min(minX, point.x);
            minY = Math.min(minY, point.y);
            maxX = Math.max(maxX, point.x);
            maxY = Math.max(maxY, point.y);
        }
        if (!Double.isFinite(minX)) {
            return List.of();
        }
        List<Vec2d> points = new ArrayList<>();
        checkCellBudget((long) (int) Math.ceil(maxX) - (int) Math.floor(minX) + 1,
            (long) (int) Math.ceil(maxY) - (int) Math.floor(minY) + 1,
            (int) Math.ceil(maxX), (int) Math.ceil(maxY));
        for (int x = (int) Math.floor(minX); x <= (int) Math.ceil(maxX); x++) {
            for (int z = (int) Math.floor(minY); z <= (int) Math.ceil(maxY); z++) {
                Vec2d cell = new Vec2d(x, z);
                if (pointInPolygon(cell, polygon)) {
                    points.add(cell);
                }
            }
        }
        return points;
    }

    /**
     * 画布坐标转 Minecraft 方块 XZ（Y 由调用方指定）
     */
    public static BlockPos canvasToBlockXZ(Vec2d canvasPos, ICoordinateService transformer) {
        return com.plot.core.geometry.WorldCoordinateUtils.canvasToBlockXZ(canvasPos, transformer);
    }

    private static List<Vec2d> copyPoints(List<Vec2d> points) {
        List<Vec2d> copy = new ArrayList<>();
        if (points != null) {
            for (Vec2d point : points) {
                copy.add(point.copy());
            }
        }
        return copy;
    }
}
