package com.plot.core.geometry.polygon;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.PolygonRegionUtils;
import com.plot.core.geometry.RegionGeometry;

import java.util.ArrayList;
import java.util.List;

/**
 * 带孔区域三角化：外环耳切后，对与孔相交的三角形做中点细分，
 * 仅保留完全位于所有孔外的子三角形。
 * <p>
 * 保证：任何输出三角形不会进入孔洞内部（不含孔边界上的退化情况）。
 * 孔边界附近可能留下亚像素级缝隙；面积在细分深度下收敛到净面积。
 * <p>
 * 大外环 + 内含孔洞时，固定深度四叉树可达数百万次访问，会卡死渲染线程。
 * 因此按根三角形面积自适应深度，并设置访问/输出预算；超限返回已完成部分
 * （若为空则由调用方降级为仅轮廓）。
 */
public final class RegionHoleClipTriangulator {
    private static final int MAX_SUBDIVIDE_DEPTH = 12;
    private static final int MIN_SUBDIVIDE_DEPTH = 6;
    /** 目标叶子面积（画布单位²）；用于自适应深度，兼顾孔边界面积精度与大场地性能。 */
    private static final double TARGET_LEAF_AREA = 0.02;
    /** 单次三角化允许的细分节点访问次数（含被剪枝节点）。 */
    private static final int MAX_NODE_VISITS = 250_000;
    /** 单次三角化允许输出的三角形数。 */
    private static final int MAX_OUTPUT_TRIANGLES = 24_000;

    private RegionHoleClipTriangulator() {
    }

    public record WorldTriangle(Vec2d a, Vec2d b, Vec2d c) {
        public double absoluteArea() {
            return PolygonUtils.absoluteArea(List.of(a, b, c));
        }
    }

    public static List<WorldTriangle> triangulate(RegionGeometry region) {
        if (region == null || region.isEmpty()) {
            return List.of();
        }
        List<Vec2d> outer = PolygonNormalizer.normalizeWinding(
            PolygonNormalizer.normalizeOutline(region.outerRing()),
            PolygonUtils.Winding.COUNTER_CLOCKWISE);
        if (outer.size() < 3) {
            return List.of();
        }
        PolygonTriangulator.TriangulationResult outerMesh = PolygonTriangulator.triangulate(outer);
        if (!outerMesh.success()) {
            return List.of();
        }

        List<List<Vec2d>> holes = new ArrayList<>();
        for (List<Vec2d> hole : region.holes()) {
            List<Vec2d> normalized = PolygonNormalizer.normalizeOutline(hole);
            if (normalized.size() >= 3) {
                holes.add(normalized);
            }
        }
        if (holes.isEmpty()) {
            List<WorldTriangle> plain = new ArrayList<>(outerMesh.triangles().size());
            for (PolygonTriangulator.Triangle t : outerMesh.triangles()) {
                plain.add(new WorldTriangle(outer.get(t.i0()), outer.get(t.i1()), outer.get(t.i2())));
            }
            return List.copyOf(plain);
        }

        List<WorldTriangle> result = new ArrayList<>();
        int[] visits = {0};
        for (PolygonTriangulator.Triangle t : outerMesh.triangles()) {
            Vec2d a = outer.get(t.i0());
            Vec2d b = outer.get(t.i1());
            Vec2d c = outer.get(t.i2());
            int depth = depthBudget(PolygonUtils.absoluteArea(List.of(a, b, c)));
            if (!subdivideAndKeep(a, b, c, holes, depth, result, visits)) {
                break;
            }
        }
        return result.isEmpty() ? List.of() : List.copyOf(result);
    }

    static int depthBudget(double triangleArea) {
        if (!(triangleArea > TARGET_LEAF_AREA)) {
            return MIN_SUBDIVIDE_DEPTH;
        }
        // area / 4^depth ≈ TARGET_LEAF_AREA  => depth ≈ log4(area / target)
        int depth = (int) Math.ceil(Math.log(triangleArea / TARGET_LEAF_AREA) / Math.log(4.0));
        return Math.min(MAX_SUBDIVIDE_DEPTH, Math.max(MIN_SUBDIVIDE_DEPTH, depth));
    }

    static boolean subdivideAndKeep(
            Vec2d a,
            Vec2d b,
            Vec2d c,
            List<List<Vec2d>> holes,
            int depth,
            List<WorldTriangle> out,
            int[] visits) {
        if (++visits[0] > MAX_NODE_VISITS || out.size() >= MAX_OUTPUT_TRIANGLES) {
            return false;
        }
        if (PolygonUtils.absoluteArea(List.of(a, b, c)) <= PolygonUtils.MIN_AREA) {
            return true;
        }
        boolean aIn = insideAnyHole(a, holes);
        boolean bIn = insideAnyHole(b, holes);
        boolean cIn = insideAnyHole(c, holes);
        boolean crosses = edgesCrossAnyHole(a, b, c, holes)
            || anyHoleVertexInsideTriangle(a, b, c, holes);
        // 仅当三顶点且质心位于同一个孔洞内且不与任何孔洞边界相交时才可安全丢弃，避免跨多孔/凹孔误删实体区域
        if (aIn && bIn && cIn && !crosses && triangleFullyInsideSingleHole(a, b, c, holes)) {
            return true;
        }
        if (!aIn && !bIn && !cIn && !crosses) {
            if (out.size() >= MAX_OUTPUT_TRIANGLES) {
                return false;
            }
            out.add(new WorldTriangle(a.copy(), b.copy(), c.copy()));
            return true;
        }
        if (depth <= 0) {
            // 安全降级：丢弃仍与孔相交的叶子，避免错误填充
            return true;
        }
        Vec2d ab = midpoint(a, b);
        Vec2d bc = midpoint(b, c);
        Vec2d ca = midpoint(c, a);
        return subdivideAndKeep(a, ab, ca, holes, depth - 1, out, visits)
            && subdivideAndKeep(b, bc, ab, holes, depth - 1, out, visits)
            && subdivideAndKeep(c, ca, bc, holes, depth - 1, out, visits)
            && subdivideAndKeep(ab, bc, ca, holes, depth - 1, out, visits);
    }

    /** 兼容旧测试入口：无预算参数时使用共享计数器。 */
    static void subdivideAndKeep(
            Vec2d a,
            Vec2d b,
            Vec2d c,
            List<List<Vec2d>> holes,
            int depth,
            List<WorldTriangle> out) {
        subdivideAndKeep(a, b, c, holes, depth, out, new int[] {0});
    }

    private static boolean triangleFullyInsideSingleHole(Vec2d a, Vec2d b, Vec2d c, List<List<Vec2d>> holes) {
        Vec2d centroid = new Vec2d((a.x + b.x + c.x) / 3.0, (a.y + b.y + c.y) / 3.0);
        for (List<Vec2d> hole : holes) {
            if (PolygonRegionUtils.containsPoint(hole, List.of(), a)
                    && PolygonRegionUtils.containsPoint(hole, List.of(), b)
                    && PolygonRegionUtils.containsPoint(hole, List.of(), c)
                    && PolygonRegionUtils.containsPoint(hole, List.of(), centroid)) {
                return true;
            }
        }
        return false;
    }

    private static boolean insideAnyHole(Vec2d point, List<List<Vec2d>> holes) {
        for (List<Vec2d> hole : holes) {
            if (PolygonRegionUtils.containsPoint(hole, List.of(), point)) {
                return true;
            }
        }
        return false;
    }

    private static boolean edgesCrossAnyHole(Vec2d a, Vec2d b, Vec2d c, List<List<Vec2d>> holes) {
        for (List<Vec2d> hole : holes) {
            if (PolygonBoolean.intersectsSegment(hole, a, b)
                || PolygonBoolean.intersectsSegment(hole, b, c)
                || PolygonBoolean.intersectsSegment(hole, c, a)) {
                return true;
            }
        }
        return false;
    }

    private static boolean anyHoleVertexInsideTriangle(
            Vec2d a, Vec2d b, Vec2d c, List<List<Vec2d>> holes) {
        for (List<Vec2d> hole : holes) {
            for (Vec2d hv : hole) {
                if (pointInTriangle(hv, a, b, c)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean pointInTriangle(Vec2d p, Vec2d a, Vec2d b, Vec2d c) {
        double area2 = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
        double sign = area2 >= 0 ? 1.0 : -1.0;
        double c1 = ((b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)) * sign;
        double c2 = ((c.x - b.x) * (p.y - b.y) - (c.y - b.y) * (p.x - b.x)) * sign;
        double c3 = ((a.x - c.x) * (p.y - c.y) - (a.y - c.y) * (p.x - c.x)) * sign;
        double tol = -1e-9 * Math.max(1.0, Math.abs(area2));
        return c1 >= tol && c2 >= tol && c3 >= tol;
    }

    private static Vec2d midpoint(Vec2d a, Vec2d b) {
        return new Vec2d((a.x + b.x) * 0.5, (a.y + b.y) * 0.5);
    }
}
