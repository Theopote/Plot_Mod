package com.plot.plugin.earthwork.overlay;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.RegionGeometry;
import com.plot.core.geometry.polygon.PolygonNormalizer;
import com.plot.core.geometry.polygon.PolygonTriangulator;
import com.plot.core.geometry.polygon.PolygonUtils;
import com.plot.core.geometry.polygon.RegionHoleClipTriangulator;
import com.plot.core.runtime.PlotExecutors;
import com.plot.ui.canvas.CanvasCamera;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按区域 ID + 几何版本缓存世界坐标三角形；画布平移/缩放只做屏幕投影。
 * <p>
 * 多孔洞走 {@link RegionHoleClipTriangulator}（外环耳切 + 孔外半平面裁剪）；
 * 失败则不填充（仅轮廓），绝不使用重心过滤冒充正确性。
 * <p>
 * 显示路径（{@link #resolveScreenTriangles}）对带孔几何异步三角化：首帧只画轮廓，
 * 后台算完后下一帧出现填充，避免点开土方插件时渲染线程顿挫。
 * {@link #resolveWorldTriangles} 仍同步，供测试与需要完整网格的调用方使用。
 */
public final class EarthworkRegionTriangulationCache {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/EarthworkTriangulation");
    private static final int MAX_ENTRIES = 128;

    private static final Map<String, CachedMesh> CACHE = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CachedMesh> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    /** regionId → 正在后台计算的 geometryVersion。 */
    private static final ConcurrentHashMap<String, Long> PENDING = new ConcurrentHashMap<>();

    private EarthworkRegionTriangulationCache() {
    }

    public record ScreenTriangle(float ax, float ay, float bx, float by, float cx, float cy) {
    }

    public record WorldTriangle(Vec2d a, Vec2d b, Vec2d c) {
        public double absoluteArea() {
            return PolygonUtils.absoluteArea(List.of(a, b, c));
        }

        static WorldTriangle from(RegionHoleClipTriangulator.WorldTriangle t) {
            return new WorldTriangle(t.a(), t.b(), t.c());
        }
    }

    /**
     * 画布显示用：缓存命中立即投影；带孔未缓存时调度后台三角化并本帧返回空（仅轮廓）。
     */
    public static List<ScreenTriangle> resolveScreenTriangles(
            EarthworkRegionOverlayEntry entry,
            CanvasCamera camera) {
        if (entry == null || camera == null || entry.outerPoints().size() < 3) {
            return List.of();
        }
        CachedMesh mesh = resolveMeshForDisplay(entry);
        if (mesh == null || mesh.worldTriangles.isEmpty()) {
            return List.of();
        }
        List<ScreenTriangle> screen = new ArrayList<>(mesh.worldTriangles.size());
        for (WorldTriangle triangle : mesh.worldTriangles) {
            Vec2d a = camera.worldToScreen(triangle.a);
            Vec2d b = camera.worldToScreen(triangle.b);
            Vec2d c = camera.worldToScreen(triangle.c);
            screen.add(new ScreenTriangle(
                (float) a.x, (float) a.y,
                (float) b.x, (float) b.y,
                (float) c.x, (float) c.y));
        }
        return screen;
    }

    /** 同步解析世界网格（测试/需要完整结果时使用）。 */
    public static List<WorldTriangle> resolveWorldTriangles(EarthworkRegionOverlayEntry entry) {
        CachedMesh mesh = resolveMeshSync(entry);
        if (mesh == null) {
            return List.of();
        }
        return mesh.worldTriangles;
    }

    public static void invalidate(String regionId) {
        if (regionId == null || regionId.isBlank()) {
            return;
        }
        PENDING.remove(regionId);
        synchronized (CACHE) {
            CACHE.remove(regionId);
        }
    }

    public static void clear() {
        PENDING.clear();
        synchronized (CACHE) {
            CACHE.clear();
        }
    }

    /** 是否有该区域的后台三角化在途（测试/诊断）。 */
    public static boolean isBuildPending(String regionId) {
        return regionId != null && PENDING.containsKey(regionId);
    }

    static int sizeForTest() {
        synchronized (CACHE) {
            return CACHE.size();
        }
    }

    /**
     * 显示路径：无孔同步；有孔未命中则异步，本帧不阻塞。
     */
    private static CachedMesh resolveMeshForDisplay(EarthworkRegionOverlayEntry entry) {
        CachedMesh cached = getCached(entry);
        if (cached != null) {
            return cached;
        }
        if (entry.holes() != null && !entry.holes().isEmpty()) {
            scheduleAsyncBuild(entry);
            return null;
        }
        return resolveMeshSync(entry);
    }

    private static CachedMesh resolveMeshSync(EarthworkRegionOverlayEntry entry) {
        if (entry == null || entry.outerPoints().size() < 3) {
            return null;
        }
        CachedMesh cached = getCached(entry);
        if (cached != null) {
            return cached;
        }
        CachedMesh built = buildMesh(entry);
        return storeIfCurrent(entry.regionId(), entry.geometryVersion(), built);
    }

    private static CachedMesh getCached(EarthworkRegionOverlayEntry entry) {
        synchronized (CACHE) {
            CachedMesh cached = CACHE.get(entry.regionId());
            if (cached != null && cached.geometryVersion == entry.geometryVersion()) {
                return cached;
            }
        }
        return null;
    }

    private static void scheduleAsyncBuild(EarthworkRegionOverlayEntry entry) {
        String regionId = entry.regionId();
        long version = entry.geometryVersion();
        if (!tryMarkPending(regionId, version)) {
            return;
        }
        if (PlotExecutors.isShutdown()) {
            PENDING.remove(regionId, version);
            return;
        }
        // entry / RegionGeometry 均为防御性拷贝，可安全跨线程
        RegionGeometry geometry = entry.toGeometry();
        PlotExecutors.computation().execute(() -> {
            try {
                if (PlotExecutors.isShutdown()) {
                    return;
                }
                Long pending = PENDING.get(regionId);
                if (pending == null || pending != version) {
                    return;
                }
                // 空网格也写入缓存，避免每帧对失败/超预算几何反复重调度
                List<WorldTriangle> triangles = triangulateGeometry(geometry);
                storeIfCurrent(regionId, version, new CachedMesh(version, List.copyOf(triangles)));
            } catch (Throwable t) {
                LOGGER.warn("异步三角化失败 regionId={}: {}", regionId, t.toString());
                storeIfCurrent(regionId, version, new CachedMesh(version, List.of()));
            } finally {
                PENDING.remove(regionId, version);
            }
        });
    }

    private static boolean tryMarkPending(String regionId, long version) {
        Long existing = PENDING.putIfAbsent(regionId, version);
        if (existing == null) {
            return true;
        }
        if (existing == version) {
            return false;
        }
        return PENDING.replace(regionId, existing, version);
    }

    private static CachedMesh storeIfCurrent(String regionId, long version, CachedMesh built) {
        synchronized (CACHE) {
            CachedMesh raced = CACHE.get(regionId);
            if (raced != null && raced.geometryVersion == version) {
                return raced;
            }
            // 若已有更新版本，丢弃本次结果
            if (raced != null && raced.geometryVersion > version) {
                return raced;
            }
            Long pending = PENDING.get(regionId);
            if (pending != null && pending > version) {
                return raced;
            }
            if (built != null) {
                CACHE.put(regionId, built);
                return built;
            }
            CACHE.remove(regionId);
            return null;
        }
    }

    private static CachedMesh buildMesh(EarthworkRegionOverlayEntry entry) {
        List<WorldTriangle> triangles = triangulateGeometry(entry.toGeometry());
        return new CachedMesh(entry.geometryVersion(), List.copyOf(triangles));
    }

    /**
     * 无孔：标准耳切；有孔：外环耳切 + 孔外裁剪。失败返回空（安全降级为轮廓）。
     */
    static List<WorldTriangle> triangulateGeometry(RegionGeometry geometry) {
        if (geometry == null || geometry.isEmpty()) {
            return List.of();
        }
        if (!geometry.hasHoles()) {
            List<Vec2d> vertices = PolygonNormalizer.normalizeOutline(geometry.outerRing());
            PolygonTriangulator.TriangulationResult result = PolygonTriangulator.triangulate(vertices);
            if (!result.success()) {
                return List.of();
            }
            List<WorldTriangle> triangles = new ArrayList<>(result.triangles().size());
            for (PolygonTriangulator.Triangle t : result.triangles()) {
                triangles.add(new WorldTriangle(
                    vertices.get(t.i0()), vertices.get(t.i1()), vertices.get(t.i2())));
            }
            return triangles;
        }
        List<RegionHoleClipTriangulator.WorldTriangle> clipped =
            RegionHoleClipTriangulator.triangulate(geometry);
        if (clipped.isEmpty()) {
            return List.of();
        }
        List<WorldTriangle> triangles = new ArrayList<>(clipped.size());
        for (RegionHoleClipTriangulator.WorldTriangle t : clipped) {
            triangles.add(WorldTriangle.from(t));
        }
        return triangles;
    }

    private record CachedMesh(long geometryVersion, List<WorldTriangle> worldTriangles) {
    }
}
