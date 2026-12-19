package com.plot.core.geometry.polygon;

import com.plot.api.geometry.Vec2d;

import java.util.ArrayList;
import java.util.List;

/**
 * 简单多边形耳切三角化（Phase 1：凸/简单多边形）。
 */
public final class PolygonTriangulator {
    private PolygonTriangulator() {
    }

    public record Triangle(int i0, int i1, int i2) {
    }

    public record TriangulationResult(List<Triangle> triangles, boolean success, String issue) {
        public static TriangulationResult ok(List<Triangle> triangles) {
            return new TriangulationResult(List.copyOf(triangles), true, "");
        }

        public static TriangulationResult fail(String issue) {
            return new TriangulationResult(List.of(), false, issue);
        }
    }

    public static TriangulationResult triangulate(List<Vec2d> points) {
        List<Vec2d> polygon = PolygonNormalizer.normalizeOutline(points);
        if (polygon.size() < 3) {
            return TriangulationResult.fail("too_few_vertices");
        }
        PolygonValidator.ValidationResult validation = PolygonValidator.validateSimplePolygon(polygon);
        if (!validation.valid()) {
            return TriangulationResult.fail(String.join(",", validation.issues()));
        }
        return earClip(polygon);
    }

    /**
     * 孔洞桥接多边形三角化：允许桥接点处的非相邻重复顶点（零宽度走廊）。
     * 仅去除连续重复点，不做完整 normalize（以免破坏桥接结构）。
     */
    public static TriangulationResult triangulateBridged(List<Vec2d> points) {
        List<Vec2d> polygon = PolygonNormalizer.removeDuplicateVertices(points);
        if (polygon.size() < 3) {
            return TriangulationResult.fail("too_few_vertices");
        }
        if (!PolygonValidator.hasFiniteCoordinates(polygon)) {
            return TriangulationResult.fail("non_finite_coordinates");
        }
        if (PolygonUtils.absoluteArea(polygon) <= PolygonUtils.MIN_AREA) {
            return TriangulationResult.fail("degenerate_area");
        }
        return earClip(polygon);
    }

    private static TriangulationResult earClip(List<Vec2d> polygon) {
        List<Integer> indices = new ArrayList<>(polygon.size());
        boolean isCcw = PolygonUtils.signedArea(polygon) >= 0.0;
        if (isCcw) {
            for (int i = 0; i < polygon.size(); i++) {
                indices.add(i);
            }
        } else {
            // 顺时针输入按逆序排列索引为 CCW 进行耳切，返回的 Triangle 索引仍对应原顶点列表
            for (int i = polygon.size() - 1; i >= 0; i--) {
                indices.add(i);
            }
        }

        List<Triangle> triangles = new ArrayList<>();
        int guard = 0;
        while (indices.size() > 3 && guard++ < polygon.size() * polygon.size()) {
            boolean earRemoved = false;
            int count = indices.size();
            for (int i = 0; i < count; i++) {
                int prev = indices.get((i - 1 + count) % count);
                int current = indices.get(i);
                int next = indices.get((i + 1) % count);
                if (!isEar(polygon, indices, prev, current, next)) {
                    continue;
                }
                triangles.add(new Triangle(prev, current, next));
                indices.remove(i);
                earRemoved = true;
                break;
            }
            if (!earRemoved) {
                // 若一轮未找到严格正面积耳朵，尝试移除切耳后新产生的共线顶点
                boolean removedCollinear = false;
                for (int i = 0; i < count; i++) {
                    Vec2d a = polygon.get(indices.get((i - 1 + count) % count));
                    Vec2d b = polygon.get(indices.get(i));
                    Vec2d c = polygon.get(indices.get((i + 1) % count));
                    double cross = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
                    if (Math.abs(cross) <= PolygonUtils.DEFAULT_EPSILON) {
                        indices.remove(i);
                        removedCollinear = true;
                        break;
                    }
                }
                if (!removedCollinear) {
                    return TriangulationResult.fail("ear_clipping_stalled");
                }
            }
        }

        if (indices.size() == 3) {
            Vec2d a = polygon.get(indices.get(0));
            Vec2d b = polygon.get(indices.get(1));
            Vec2d c = polygon.get(indices.get(2));
            double area2 = Math.abs((b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x));
            if (area2 > PolygonUtils.DEFAULT_EPSILON) {
                triangles.add(new Triangle(indices.get(0), indices.get(1), indices.get(2)));
            }
            return triangles.isEmpty() ? TriangulationResult.fail("degenerate_area") : TriangulationResult.ok(triangles);
        }
        return TriangulationResult.fail("triangulation_incomplete");
    }

    private static boolean isEar(
            List<Vec2d> polygon,
            List<Integer> indices,
            int prev,
            int current,
            int next) {
        Vec2d a = polygon.get(prev);
        Vec2d b = polygon.get(current);
        Vec2d c = polygon.get(next);
        if ((b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x) <= PolygonUtils.DEFAULT_EPSILON) {
            return false;
        }
        for (int index : indices) {
            if (index == prev || index == current || index == next) {
                continue;
            }
            Vec2d p = polygon.get(index);
            // 桥接多边形允许非相邻重合顶点，与三角形三顶点重合的不视为落在三角形内部
            if (p.distance(a) <= PolygonUtils.DEFAULT_EPSILON
                    || p.distance(b) <= PolygonUtils.DEFAULT_EPSILON
                    || p.distance(c) <= PolygonUtils.DEFAULT_EPSILON) {
                continue;
            }
            if (pointInTriangle(p, a, b, c)) {
                return false;
            }
        }
        return true;
    }

    private static boolean pointInTriangle(Vec2d point, Vec2d a, Vec2d b, Vec2d c) {
        // 使用有符号叉积同侧判定（对 CCW 三角形尺度无关，避免绝对面积阈值在大/小尺度下失真）
        double c1 = (b.x - a.x) * (point.y - a.y) - (b.y - a.y) * (point.x - a.x);
        double c2 = (c.x - b.x) * (point.y - b.y) - (c.y - b.y) * (point.x - b.x);
        double c3 = (a.x - c.x) * (point.y - c.y) - (a.y - c.y) * (point.x - c.x);
        double tol = -1e-9 * Math.max(1.0, Math.abs((b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)));
        return c1 >= tol && c2 >= tol && c3 >= tol;
    }
}
