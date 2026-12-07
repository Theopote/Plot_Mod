package com.plot.plugin.road.overlay;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.geometry.RoadCorridorGeometry;
import com.plot.ui.canvas.CanvasCamera;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.4.4 (G44-06): 验证 {@link RoadOverlayRenderer} 按不可变几何实例缓存三角化/自交结果，
 * 平移缩放不重建缓存，且视口裁剪（含旋转角）准确跳过视口外走廊。
 */
class RoadOverlayRenderCacheAndCullingTest {

    @Test
    void corridorTriangulationCacheComputesOnceAcrossRepeatedFrames() {
        RoadOverlayRenderer.clearRenderCacheForTest();
        RoadCorridorGeometry corridor = rectCorridor(0, 0, 40, 10);

        RoadOverlayRenderer.CorridorRenderCache first = RoadOverlayRenderer.getOrComputeRenderCache(corridor);
        assertEquals(1L, RoadOverlayRenderer.cacheComputeCountForTest());
        assertEquals(0L, RoadOverlayRenderer.cacheHitCountForTest());
        assertTrue(first.hasBounds);
        assertFalse(first.fillTriangles.isEmpty());
        assertFalse(first.primaryFillSelfIntersects);

        // 模拟连续 100 帧渲染（画布平移/缩放不改变 RoadCorridorGeometry 实例）
        for (int frame = 0; frame < 100; frame++) {
            RoadOverlayRenderer.CorridorRenderCache cached = RoadOverlayRenderer.getOrComputeRenderCache(corridor);
            assertSame(first, cached);
        }
        assertEquals(1L, RoadOverlayRenderer.cacheComputeCountForTest(),
            "G44-06: Triangulation and self-intersection must compute only ONCE per immutable geometry");
        assertEquals(100L, RoadOverlayRenderer.cacheHitCountForTest());
    }

    @Test
    void viewportCullingSkipsOffScreenCorridorsAndHandlesRotation() {
        CanvasCamera camera = new CanvasCamera();
        camera.setZoom(1.0f);
        camera.setPosition(new Vec2d(0, 0));
        float[] scratch = new float[2];

        // 屏幕视口 [0, 0] ~ [800, 600]
        assertTrue(RoadOverlayRenderer.isWorldAabbVisible(
            camera, -10, -10, 50, 50, 0f, 0f, 800f, 600f, scratch),
            "On-screen corridor must be visible");
        assertFalse(RoadOverlayRenderer.isWorldAabbVisible(
            camera, 5000, 5000, 5100, 5100, 0f, 0f, 800f, 600f, scratch),
            "Far off-screen corridor must be culled");

        // 旋转 45° 后仍能准确判断可见/不可见
        camera.setRotation((float) (Math.PI / 4.0));
        assertTrue(RoadOverlayRenderer.isWorldAabbVisible(
            camera, -20, -20, 20, 20, 0f, 0f, 800f, 600f, scratch));
        assertFalse(RoadOverlayRenderer.isWorldAabbVisible(
            camera, 8000, -8000, 8100, -7900, 0f, 0f, 800f, 600f, scratch));
    }

    private static RoadCorridorGeometry rectCorridor(double x0, double z0, double x1, double z1) {
        List<Vec2d> contour = List.of(
            new Vec2d(x0, z0),
            new Vec2d(x1, z0),
            new Vec2d(x1, z1),
            new Vec2d(x0, z1));
        List<Vec2d> left = List.of(new Vec2d(x0, z0), new Vec2d(x1, z0));
        List<Vec2d> right = List.of(new Vec2d(x0, z1), new Vec2d(x1, z1));
        List<Vec2d> center = List.of(new Vec2d(x0, (z0 + z1) * 0.5), new Vec2d(x1, (z0 + z1) * 0.5));
        return new RoadCorridorGeometry(center, left, right, List.of(contour), false, List.of());
    }
}
