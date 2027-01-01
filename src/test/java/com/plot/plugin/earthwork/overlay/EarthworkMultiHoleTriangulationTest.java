package com.plot.plugin.earthwork.overlay;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.PolygonRegionUtils;
import com.plot.core.geometry.RegionGeometry;
import com.plot.plugin.earthwork.model.EarthworkProject;
import com.plot.plugin.earthwork.model.GradingRegion;
import com.plot.plugin.earthwork.ui.EarthworkOverviewRenderer;
import com.plot.ui.canvas.CanvasCamera;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.plot.plugin.earthwork.EarthworkTestFixtures.rectangleOutline;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 多孔洞几何回归：三角形不得实质进入孔洞，总面积应接近净面积。
 */
class EarthworkMultiHoleTriangulationTest {
    /** 细分在孔边界会丢弃相交叶子，允许小比例面积误差。 */
    private static final double AREA_REL_TOLERANCE = 0.03;

    @BeforeEach
    void clearCache() {
        EarthworkRegionTriangulationCache.clear();
    }

    @Test
    void singleLargeHole_meshAreaMatchesNetAndAvoidsHole() {
        GradingRegion region = regionWithHoles(
            "single",
            rectangleOutline(0, 20, 0, 20),
            List.of(rectangleOutline(5, 15, 5, 15)));
        assertMeshValid(region);
    }

    @Test
    void twoDisjointHoles_meshAreaMatchesNetAndAvoidsBothHoles() {
        GradingRegion region = regionWithHoles(
            "two",
            rectangleOutline(0, 30, 0, 20),
            List.of(
                rectangleOutline(2, 8, 4, 14),
                rectangleOutline(18, 26, 4, 14)));
        assertMeshValid(region);
    }

    @Test
    void concaveOuterWithTwoHoles_meshAreaMatchesNet() {
        // 凹多边形：C 形外环
        List<Vec2d> concave = List.of(
            new Vec2d(0, 0),
            new Vec2d(20, 0),
            new Vec2d(20, 6),
            new Vec2d(8, 6),
            new Vec2d(8, 14),
            new Vec2d(20, 14),
            new Vec2d(20, 20),
            new Vec2d(0, 20));
        List<Vec2d> holeA = rectangleOutline(2, 5, 2, 5);
        List<Vec2d> holeB = rectangleOutline(2, 5, 15, 18);
        GradingRegion region = regionWithHoles("concave", concave, List.of(holeA, holeB));
        assertMeshValid(region);
    }

    @Test
    void clipTriangulatorProducesMeshForTwoHoles() {
        RegionGeometry geometry = RegionGeometry.of(
            rectangleOutline(0, 20, 0, 20),
            List.of(
                rectangleOutline(2, 6, 2, 6),
                rectangleOutline(12, 16, 12, 16)));
        var mesh = com.plot.core.geometry.polygon.RegionHoleClipTriangulator.triangulate(geometry);
        assertFalse(mesh.isEmpty());
        double net = Math.abs(PolygonRegionUtils.computeSignedArea(
            geometry.outerRing(), geometry.holes()));
        double meshArea = mesh.stream().mapToDouble(t -> t.absoluteArea()).sum();
        assertEquals(net, meshArea, Math.max(1.0, net * AREA_REL_TOLERANCE));
    }

    /**
     * 显示路径对带孔几何异步三角化：首帧不阻塞（空填充），后台完成后可取到网格。
     */
    @Test
    void screenResolve_asyncFillForHoledRegion_doesNotBlockFirstCall() throws Exception {
        GradingRegion region = regionWithHoles(
            "async-hole",
            rectangleOutline(0, 20, 0, 20),
            List.of(rectangleOutline(5, 15, 5, 15)));
        EarthworkProject project = new EarthworkProject();
        project.addRegion(region);
        EarthworkRegionOverlayEntry entry = EarthworkRegionOverlayController.snapshot(
            project, region.getId(), List.of(), false, true).getFirst();
        CanvasCamera camera = new CanvasCamera();

        long started = System.nanoTime();
        List<EarthworkRegionTriangulationCache.ScreenTriangle> first =
            EarthworkRegionTriangulationCache.resolveScreenTriangles(entry, camera);
        long firstCallMs = (System.nanoTime() - started) / 1_000_000L;
        assertTrue(first.isEmpty(), "first display frame must not wait for hole-clip fill");
        assertTrue(firstCallMs < 50L, () -> "first screen resolve blocked for " + firstCallMs + " ms");

        long deadline = System.currentTimeMillis() + 3_000L;
        List<EarthworkRegionTriangulationCache.ScreenTriangle> filled = List.of();
        while (System.currentTimeMillis() < deadline) {
            filled = EarthworkRegionTriangulationCache.resolveScreenTriangles(entry, camera);
            if (!filled.isEmpty()) {
                break;
            }
            if (!EarthworkRegionTriangulationCache.isBuildPending(region.getId())
                && EarthworkRegionTriangulationCache.sizeForTest() > 0) {
                // 后台结束但网格为空（超预算等）——仍算异步路径完成
                break;
            }
            Thread.sleep(20L);
        }
        assertFalse(
            EarthworkRegionTriangulationCache.isBuildPending(region.getId()),
            "async triangulation should finish");
        assertFalse(filled.isEmpty(), "small holed region should produce fill mesh asynchronously");
    }

    /**
     * 回归：大矩形内含圆形孔（对标用户土方工程数据）不得把渲染线程卡死。
     * 超预算时允许返回空网格（叠加层降级为仅轮廓），但必须在短时间内结束。
     */
    @Test
    void largeOuterWithCircularHole_finishesQuicklyWithoutHang() {
        List<Vec2d> outer = rectangleOutline(555, 858, 742, 1002);
        List<Vec2d> hole = new java.util.ArrayList<>(38);
        double cx = 718.0;
        double cy = 874.0;
        double rx = 77.5;
        double ry = 77.5;
        for (int i = 0; i < 38; i++) {
            double ang = i * (Math.PI * 2.0 / 38.0);
            hole.add(new Vec2d(cx + Math.cos(ang) * rx, cy + Math.sin(ang) * ry));
        }
        RegionGeometry geometry = RegionGeometry.of(outer, List.of(hole));
        long started = System.nanoTime();
        var mesh = com.plot.core.geometry.polygon.RegionHoleClipTriangulator.triangulate(geometry);
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        // Budget caps work; wall-clock bound is intentionally loose for loaded Windows CI runners.
        assertTrue(elapsedMs < 8_000L,
            () -> "hole-clip triangulation hung: " + elapsedMs + " ms, triangles=" + mesh.size());
        // 允许预算耗尽后降级为空；若产出网格则不得进入孔洞
        for (var triangle : mesh) {
            Vec2d c = new Vec2d(
                (triangle.a().x + triangle.b().x + triangle.c().x) / 3.0,
                (triangle.a().y + triangle.b().y + triangle.c().y) / 3.0);
            assertFalse(PolygonRegionUtils.containsPoint(hole, List.of(), c));
        }
    }

    @Test
    void stableColorIndexIndependentOfListOrder() {
        String idA = "region-alpha-stable";
        String idB = "region-beta-stable";
        int colorA = EarthworkOverviewRenderer.stableColorIndex(idA);
        int colorB = EarthworkOverviewRenderer.stableColorIndex(idB);
        assertEquals(colorA, EarthworkOverviewRenderer.stableColorIndex(idA));
        assertEquals(colorB, EarthworkOverviewRenderer.stableColorIndex(idB));
        // 不同 ID 在常见情况下应有机会不同色（不强制，但至少索引稳定）
        assertTrue(colorA >= 0 && colorA < 6);
        assertTrue(colorB >= 0 && colorB < 6);
    }

    private static GradingRegion regionWithHoles(String id, List<Vec2d> outer, List<List<Vec2d>> holes) {
        GradingRegion region = new GradingRegion(id, outer);
        region.setHoles(holes);
        EarthworkProject project = new EarthworkProject();
        project.addRegion(region);
        return region;
    }

    private static void assertMeshValid(GradingRegion region) {
        EarthworkProject project = new EarthworkProject();
        project.addRegion(region);
        EarthworkRegionOverlayEntry entry = EarthworkRegionOverlayController.snapshot(
            project, region.getId(), List.of(), false, true).getFirst();

        List<EarthworkRegionTriangulationCache.WorldTriangle> triangles =
            EarthworkRegionTriangulationCache.resolveWorldTriangles(entry);
        assertFalse(triangles.isEmpty(), "triangulation must succeed for multi-hole region");

        double netArea = Math.abs(PolygonRegionUtils.computeSignedArea(
            region.getOuterPoints(), region.getHoles()));
        double meshAreaSum = 0.0;
        for (EarthworkRegionTriangulationCache.WorldTriangle triangle : triangles) {
            meshAreaSum += triangle.absoluteArea();
            assertTriangleDoesNotEnterHoles(triangle, region.getHoles());
        }
        final double meshArea = meshAreaSum;
        double tol = Math.max(1.0, netArea * AREA_REL_TOLERANCE);
        assertEquals(netArea, meshArea, tol,
            () -> "meshArea=" + meshArea + " netArea=" + netArea);
        // 网格不得大于净面积（允许浮点误差）
        assertTrue(meshArea <= netArea + tol);
    }

    /**
     * 用三角形重心 + 三等分点采样：任一点落入孔洞则失败。
     * （完整桥接网格下这些采样点都应在净区域内。）
     */
    private static void assertTriangleDoesNotEnterHoles(
            EarthworkRegionTriangulationCache.WorldTriangle triangle,
            List<List<Vec2d>> holes) {
        Vec2d[] samples = {
            centroid(triangle),
            midpoint(triangle.a(), triangle.b()),
            midpoint(triangle.b(), triangle.c()),
            midpoint(triangle.c(), triangle.a()),
            // 靠近重心的内点
            lerp(triangle.a(), centroid(triangle), 0.5),
            lerp(triangle.b(), centroid(triangle), 0.5),
            lerp(triangle.c(), centroid(triangle), 0.5)
        };
        for (Vec2d sample : samples) {
            for (List<Vec2d> hole : holes) {
                assertFalse(
                    PolygonRegionUtils.containsPoint(hole, List.of(), sample),
                    () -> "sample " + sample + " inside hole");
            }
        }
    }

    private static Vec2d centroid(EarthworkRegionTriangulationCache.WorldTriangle t) {
        return new Vec2d(
            (t.a().x + t.b().x + t.c().x) / 3.0,
            (t.a().y + t.b().y + t.c().y) / 3.0);
    }

    private static Vec2d midpoint(Vec2d a, Vec2d b) {
        return new Vec2d((a.x + b.x) * 0.5, (a.y + b.y) * 0.5);
    }

    private static Vec2d lerp(Vec2d a, Vec2d b, double t) {
        return new Vec2d(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t);
    }
}
