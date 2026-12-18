package com.plot.plugin.road.overlay;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.polygon.PolygonTriangulator;
import com.plot.core.geometry.polygon.PolygonValidator;
import com.plot.core.geometry.polygon.RegionTriangulator;
import com.plot.plugin.road.geometry.RoadCorridorGeometry;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.canvas.CanvasCamera;
import imgui.ImColor;
import imgui.ImDrawList;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 道路走廊画布叠加层渲染（L1/L2，与 Ghost Block 预览无关）。
 * <p>
 * Phase 2.6.4.4 (G44-06):
 * <ul>
 *   <li>按不可变 {@link RoadCorridorGeometry} 实例弱引用缓存三角化结果、自交标志与世界 AABB，消除每帧重复 O(n²) 耳切法与自交检测；</li>
 *   <li>平移/缩放画布仅更新屏幕投影，不重建三角化缓存；</li>
 *   <li>支持画布裁剪矩形视口裁剪（兼容任意旋转角），跳过完全在视口外的走廊；</li>
 *   <li>复用 {@code float[2]} 缓冲区调用 {@link CanvasCamera#worldToScreen(double, double, float[])}，消除逐顶点 {@link Vec2d} 分配。</li>
 * </ul>
 */
public final class RoadOverlayRenderer {
    private static final float DASH_ON = 7f;
    private static final float DASH_OFF = 5f;
    private static final float DIRECTION_ARROW_SIZE = 8f;
    /** 超长走廊跳过填充三角化，避免耳切法 O(n²) 卡死主线程。 */
    private static final int MAX_FILL_VERTICES = 512;
    /** 视口裁剪外扩余量（像素），覆盖线宽、箭头与接缝标记。 */
    private static final float VIEWPORT_CULL_MARGIN_PX = 24f;

    private static final Map<RoadCorridorGeometry, CorridorRenderCache> GEOMETRY_CACHE =
        Collections.synchronizedMap(new WeakHashMap<>());
    private static final AtomicLong CACHE_COMPUTE_COUNT = new AtomicLong();
    private static final AtomicLong CACHE_HIT_COUNT = new AtomicLong();

    static final class CorridorRenderCache {
        final boolean hasBounds;
        final double minX;
        final double minZ;
        final double maxX;
        final double maxZ;
        final List<Vec2d> fillVertices;
        final List<PolygonTriangulator.Triangle> fillTriangles;
        final boolean primaryFillSelfIntersects;

        CorridorRenderCache(
                boolean hasBounds,
                double minX,
                double minZ,
                double maxX,
                double maxZ,
                List<Vec2d> fillVertices,
                List<PolygonTriangulator.Triangle> fillTriangles,
                boolean primaryFillSelfIntersects) {
            this.hasBounds = hasBounds;
            this.minX = minX;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxZ = maxZ;
            this.fillVertices = fillVertices;
            this.fillTriangles = fillTriangles;
            this.primaryFillSelfIntersects = primaryFillSelfIntersects;
        }
    }

    private RoadOverlayRenderer() {
    }

    public static void render(ImDrawList drawList, CanvasCamera camera, List<RoadOverlayEntry> entries) {
        render(drawList, camera, entries, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
            Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
    }

    public static void render(
            ImDrawList drawList,
            CanvasCamera camera,
            List<RoadOverlayEntry> entries,
            float clipMinX,
            float clipMinY,
            float clipMaxX,
            float clipMaxY) {
        if (drawList == null || camera == null || entries == null || entries.isEmpty()) {
            return;
        }
        boolean useCulling = Float.isFinite(clipMinX) && Float.isFinite(clipMinY)
            && Float.isFinite(clipMaxX) && Float.isFinite(clipMaxY);
        float[] scratchA = new float[2];
        float[] scratchB = new float[2];
        float[] scratchC = new float[2];
        for (RoadOverlayEntry entry : entries) {
            renderEntry(drawList, camera, entry, useCulling,
                clipMinX, clipMinY, clipMaxX, clipMaxY, scratchA, scratchB, scratchC);
        }
    }

    static CorridorRenderCache getOrComputeRenderCache(RoadCorridorGeometry corridor) {
        CorridorRenderCache cached = GEOMETRY_CACHE.get(corridor);
        if (cached != null) {
            CACHE_HIT_COUNT.incrementAndGet();
            return cached;
        }
        CorridorRenderCache computed = computeRenderCache(corridor);
        GEOMETRY_CACHE.put(corridor, computed);
        CACHE_COMPUTE_COUNT.incrementAndGet();
        return computed;
    }

    static long cacheComputeCountForTest() {
        return CACHE_COMPUTE_COUNT.get();
    }

    static long cacheHitCountForTest() {
        return CACHE_HIT_COUNT.get();
    }

    static void clearRenderCacheForTest() {
        GEOMETRY_CACHE.clear();
        CACHE_COMPUTE_COUNT.set(0L);
        CACHE_HIT_COUNT.set(0L);
    }

    static boolean isWorldAabbVisible(
            CanvasCamera camera,
            double minX,
            double minZ,
            double maxX,
            double maxZ,
            float clipMinX,
            float clipMinY,
            float clipMaxX,
            float clipMaxY,
            float[] scratch) {
        float sMinX = Float.POSITIVE_INFINITY;
        float sMinY = Float.POSITIVE_INFINITY;
        float sMaxX = Float.NEGATIVE_INFINITY;
        float sMaxY = Float.NEGATIVE_INFINITY;

        camera.worldToScreen(minX, minZ, scratch);
        sMinX = Math.min(sMinX, scratch[0]);
        sMinY = Math.min(sMinY, scratch[1]);
        sMaxX = Math.max(sMaxX, scratch[0]);
        sMaxY = Math.max(sMaxY, scratch[1]);

        camera.worldToScreen(maxX, minZ, scratch);
        sMinX = Math.min(sMinX, scratch[0]);
        sMinY = Math.min(sMinY, scratch[1]);
        sMaxX = Math.max(sMaxX, scratch[0]);
        sMaxY = Math.max(sMaxY, scratch[1]);

        camera.worldToScreen(maxX, maxZ, scratch);
        sMinX = Math.min(sMinX, scratch[0]);
        sMinY = Math.min(sMinY, scratch[1]);
        sMaxX = Math.max(sMaxX, scratch[0]);
        sMaxY = Math.max(sMaxY, scratch[1]);

        camera.worldToScreen(minX, maxZ, scratch);
        sMinX = Math.min(sMinX, scratch[0]);
        sMinY = Math.min(sMinY, scratch[1]);
        sMaxX = Math.max(sMaxX, scratch[0]);
        sMaxY = Math.max(sMaxY, scratch[1]);

        return sMaxX >= clipMinX - VIEWPORT_CULL_MARGIN_PX
            && sMinX <= clipMaxX + VIEWPORT_CULL_MARGIN_PX
            && sMaxY >= clipMinY - VIEWPORT_CULL_MARGIN_PX
            && sMinY <= clipMaxY + VIEWPORT_CULL_MARGIN_PX;
    }

    private static CorridorRenderCache computeRenderCache(RoadCorridorGeometry corridor) {
        double minX = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;

        for (List<Vec2d> contour : corridor.fillContours()) {
            for (Vec2d p : contour) {
                if (p != null && Double.isFinite(p.x) && Double.isFinite(p.y)) {
                    if (p.x < minX) minX = p.x;
                    if (p.y < minZ) minZ = p.y;
                    if (p.x > maxX) maxX = p.x;
                    if (p.y > maxZ) maxZ = p.y;
                }
            }
        }
        for (Vec2d p : corridor.centerline()) {
            if (p != null && Double.isFinite(p.x) && Double.isFinite(p.y)) {
                if (p.x < minX) minX = p.x;
                if (p.y < minZ) minZ = p.y;
                if (p.x > maxX) maxX = p.x;
                if (p.y > maxZ) maxZ = p.y;
            }
        }
        boolean hasBounds = Double.isFinite(minX) && Double.isFinite(minZ)
            && Double.isFinite(maxX) && Double.isFinite(maxZ);

        List<Vec2d> fillVertices = List.of();
        List<PolygonTriangulator.Triangle> fillTriangles = List.of();
        if (!corridor.warnings().contains("fill_self_intersection")) {
            List<Vec2d> candidateVertices = null;
            if (!corridor.holes().isEmpty()) {
                int total = 0;
                for (List<Vec2d> contour : corridor.fillContours()) {
                    total += contour.size();
                }
                if (total <= MAX_FILL_VERTICES) {
                    RegionTriangulator.BridgedPolygon bridged =
                        RegionTriangulator.bridgeAllHoles(corridor.outerContour(), corridor.holes());
                    if (bridged != null) {
                        candidateVertices = bridged.vertices();
                    }
                }
            } else {
                candidateVertices = corridor.primaryFillContour();
            }
            if (candidateVertices != null && candidateVertices.size() >= 3
                    && candidateVertices.size() <= MAX_FILL_VERTICES) {
                PolygonTriangulator.TriangulationResult triangulation =
                    PolygonTriangulator.triangulate(candidateVertices);
                if (triangulation.success() && !triangulation.triangles().isEmpty()) {
                    fillVertices = candidateVertices;
                    fillTriangles = triangulation.triangles();
                }
            }
        }

        boolean selfIntersects = false;
        if (corridor.holes().isEmpty()) {
            List<Vec2d> primary = corridor.primaryFillContour();
            if (!primary.isEmpty()
                    && corridor.leftBoundary().size() >= 2
                    && corridor.rightBoundary().size() >= 2) {
                selfIntersects = PolygonValidator.hasSelfIntersection(primary);
            }
        }

        // R2-08: 自交螺旋/立交走廊无法用单轮廓耳切法三角化，改用左右边界比例推进条带填充（O(n)，支持非等点数与长螺旋）。
        if (fillTriangles.isEmpty()
                && corridor.holes().isEmpty()
                && corridor.leftBoundary().size() >= 2
                && corridor.rightBoundary().size() >= 2) {
            int totalVerts = corridor.leftBoundary().size() + corridor.rightBoundary().size();
            if (totalVerts <= MAX_STRIP_VERTICES) {
                List<Vec2d> stripVerts = new java.util.ArrayList<>(totalVerts);
                stripVerts.addAll(corridor.leftBoundary());
                stripVerts.addAll(corridor.rightBoundary());
                fillVertices = stripVerts;
                fillTriangles = buildBoundaryStripTriangles(
                    corridor.leftBoundary().size(), corridor.rightBoundary().size());
            } else {
                org.slf4j.LoggerFactory.getLogger(RoadOverlayRenderer.class).warn(
                    "道路走廊条带顶点数 {} 超过上限 {}，跳过 2D 填充仅绘制边界线",
                    totalVerts, MAX_STRIP_VERTICES);
            }
        }

        return new CorridorRenderCache(
            hasBounds, minX, minZ, maxX, maxZ,
            fillVertices, fillTriangles, selfIntersects);
    }

    static final int MAX_STRIP_VERTICES = 4096;

    /**
     * O(nL + nR) proportional triangle strip connecting left boundary [0..nL-1] and
     * right boundary [nL..nL+nR-1], handling both equal and unequal vertex counts.
     */
    static List<PolygonTriangulator.Triangle> buildBoundaryStripTriangles(int leftCount, int rightCount) {
        if (leftCount < 2 || rightCount < 2) {
            return List.of();
        }
        List<PolygonTriangulator.Triangle> tris = new java.util.ArrayList<>(leftCount + rightCount - 2);
        int i = 0;
        int j = 0;
        int maxI = leftCount - 1;
        int maxJ = rightCount - 1;
        while (i < maxI || j < maxJ) {
            boolean advanceLeft;
            if (i == maxI) {
                advanceLeft = false;
            } else if (j == maxJ) {
                advanceLeft = true;
            } else {
                double nextLeftProgress = (double) (i + 1) / maxI;
                double nextRightProgress = (double) (j + 1) / maxJ;
                advanceLeft = nextLeftProgress <= nextRightProgress;
            }
            if (advanceLeft) {
                tris.add(new PolygonTriangulator.Triangle(i, i + 1, leftCount + j));
                i++;
            } else {
                tris.add(new PolygonTriangulator.Triangle(i, leftCount + j + 1, leftCount + j));
                j++;
            }
        }
        return tris;
    }

    private static void renderEntry(
            ImDrawList drawList,
            CanvasCamera camera,
            RoadOverlayEntry entry,
            boolean useCulling,
            float clipMinX,
            float clipMinY,
            float clipMaxX,
            float clipMaxY,
            float[] scratchA,
            float[] scratchB,
            float[] scratchC) {
        RoadCorridorGeometry corridor = entry.corridorGeometry();
        if (corridor == null) {
            return;
        }
        CorridorRenderCache cache = getOrComputeRenderCache(corridor);
        CorridorRenderCache slopeCache = entry.hasSlopeBatterOverlay()
            ? getOrComputeRenderCache(entry.slopeBatterGeometry())
            : null;
        if (useCulling && cache.hasBounds) {
            double minX = cache.minX;
            double minZ = cache.minZ;
            double maxX = cache.maxX;
            double maxZ = cache.maxZ;
            if (slopeCache != null && slopeCache.hasBounds) {
                minX = Math.min(minX, slopeCache.minX);
                minZ = Math.min(minZ, slopeCache.minZ);
                maxX = Math.max(maxX, slopeCache.maxX);
                maxZ = Math.max(maxZ, slopeCache.maxZ);
            }
            if (!isWorldAabbVisible(camera, minX, minZ, maxX, maxZ,
                    clipMinX, clipMinY, clipMaxX, clipMaxY, scratchA)) {
                return;
            }
        }
        RoadOverlayStyle style = RoadOverlayStyle.forState(entry.state());
        renderFill(drawList, camera, cache, style.fillColor(), scratchA, scratchB, scratchC);
        renderCorridorOutlines(drawList, camera, corridor, cache, style, scratchA, scratchB);
        if (slopeCache != null) {
            // Outer slope envelope is an auxiliary dashed ring; do not widen pavement fill/outline.
            renderCorridorOutlines(drawList, camera, entry.slopeBatterGeometry(), slopeCache,
                RoadOverlayStyle.slopeBatter(), scratchA, scratchB);
        }
        if (style.drawCenterline() || corridor.primaryFillContour().isEmpty()) {
            renderCenterline(drawList, camera, entry.centerlinePoints(), style.outlineColor(), scratchA, scratchB);
            renderSpiralHighlights(drawList, camera, entry.spiralHighlightSegments(), scratchA, scratchB);
        }
        // 每条路径在设计链终点画方向箭头，便于识别桩号/左右侧前进方向。
        renderDirectionArrow(drawList, camera, entry.centerlinePoints(), entry.state(), scratchA, scratchB, scratchC);
        if (entry.state() == RoadOverlayState.PRIMARY && entry.profileSeamPosition() != null) {
            renderProfileSeamMarker(drawList, camera, entry.profileSeamPosition(), scratchA);
        }
    }

    private static void renderSpiralHighlights(
            ImDrawList drawList,
            CanvasCamera camera,
            List<List<Vec2d>> segments,
            float[] scratchA,
            float[] scratchB) {
        if (segments == null || segments.isEmpty()) {
            return;
        }
        // 缓和曲线用实线强调，叠在虚线中心线之上
        int color = ImColor.rgba(96, 220, 180, 255);
        for (List<Vec2d> segment : segments) {
            if (segment == null || segment.size() < 2) {
                continue;
            }
            for (int i = 0; i < segment.size() - 1; i++) {
                drawSolidSegment(drawList, camera, segment.get(i), segment.get(i + 1), color, 2.2f, scratchA, scratchB);
            }
        }
    }

    private static void renderProfileSeamMarker(
            ImDrawList drawList,
            CanvasCamera camera,
            Vec2d worldPosition,
            float[] scratch) {
        camera.worldToScreen(worldPosition.x, worldPosition.y, scratch);
        float half = 6f;
        float x = scratch[0];
        float y = scratch[1];
        int color = PluginUiColors.WARNING_STRONG;
        drawList.addLine(x - half, y - half, x + half, y + half, color, 2f);
        drawList.addLine(x - half, y + half, x + half, y - half, color, 2f);
    }

    private static void renderFill(
            ImDrawList drawList,
            CanvasCamera camera,
            CorridorRenderCache cache,
            int fillColor,
            float[] scratchA,
            float[] scratchB,
            float[] scratchC) {
        if ((fillColor >>> 24) == 0 || cache.fillTriangles.isEmpty()) {
            return;
        }
        List<Vec2d> vertices = cache.fillVertices;
        int vertexCount = vertices.size();
        for (PolygonTriangulator.Triangle triangle : cache.fillTriangles) {
            if (triangle.i0() >= vertexCount
                    || triangle.i1() >= vertexCount
                    || triangle.i2() >= vertexCount) {
                continue;
            }
            Vec2d a = vertices.get(triangle.i0());
            Vec2d b = vertices.get(triangle.i1());
            Vec2d c = vertices.get(triangle.i2());
            camera.worldToScreen(a.x, a.y, scratchA);
            camera.worldToScreen(b.x, b.y, scratchB);
            camera.worldToScreen(c.x, c.y, scratchC);
            drawList.addTriangleFilled(
                scratchA[0], scratchA[1],
                scratchB[0], scratchB[1],
                scratchC[0], scratchC[1],
                fillColor);
        }
    }

    private static void renderCorridorOutlines(
            ImDrawList drawList,
            CanvasCamera camera,
            RoadCorridorGeometry corridor,
            CorridorRenderCache cache,
            RoadOverlayStyle style,
            float[] scratchA,
            float[] scratchB) {
        if (!corridor.holes().isEmpty()) {
            for (List<Vec2d> contour : corridor.fillContours()) {
                renderPolylineOutline(drawList, camera, contour, style, true, scratchA, scratchB);
            }
            return;
        }
        List<Vec2d> fill = corridor.primaryFillContour();
        if (fill.isEmpty()) {
            return;
        }
        // 锐角自叠时闭合填充轮廓会画出领结交叉线；改为左右边界 + 端帽。
        if (cache.primaryFillSelfIntersects) {
            renderPolylineOutline(drawList, camera, corridor.leftBoundary(), style, false, scratchA, scratchB);
            renderPolylineOutline(drawList, camera, corridor.rightBoundary(), style, false, scratchA, scratchB);
            renderPolylineOutline(drawList, camera, List.of(
                corridor.leftBoundary().getFirst(),
                corridor.rightBoundary().getFirst()), style, false, scratchA, scratchB);
            renderPolylineOutline(drawList, camera, List.of(
                corridor.leftBoundary().getLast(),
                corridor.rightBoundary().getLast()), style, false, scratchA, scratchB);
            return;
        }
        renderPolylineOutline(drawList, camera, fill, style, true, scratchA, scratchB);
    }

    private static void renderPolylineOutline(
            ImDrawList drawList,
            CanvasCamera camera,
            List<Vec2d> points,
            RoadOverlayStyle style,
            boolean closed,
            float[] scratchA,
            float[] scratchB) {
        int count = points.size();
        int segments = closed ? count : count - 1;
        // 虚线相位沿整条折线连续推进；按段重启会在密采样路上连成「假实线」。
        float dashPhase = 0f;
        for (int i = 0; i < segments; i++) {
            Vec2d start = points.get(i);
            Vec2d end = points.get((i + 1) % count);
            if (style.dashed()) {
                dashPhase = drawDashedSegment(
                    drawList, camera, start, end,
                    style.outlineColor(), style.outlineThickness(), dashPhase, scratchA, scratchB);
            } else {
                drawSolidSegment(drawList, camera, start, end,
                    style.outlineColor(), style.outlineThickness(), scratchA, scratchB);
            }
        }
    }

    private static void renderCenterline(
            ImDrawList drawList,
            CanvasCamera camera,
            List<Vec2d> centerline,
            int color,
            float[] scratchA,
            float[] scratchB) {
        if (centerline == null || centerline.size() < 2) {
            return;
        }
        float dashPhase = 0f;
        for (int i = 0; i < centerline.size() - 1; i++) {
            dashPhase = drawDashedSegment(
                drawList,
                camera,
                centerline.get(i),
                centerline.get(i + 1),
                color,
                1.2f,
                dashPhase,
                scratchA,
                scratchB);
        }
    }

    private static void renderDirectionArrow(
            ImDrawList drawList,
            CanvasCamera camera,
            List<Vec2d> centerline,
            RoadOverlayState state,
            float[] scratchA,
            float[] scratchB,
            float[] scratchC) {
        if (centerline == null || centerline.size() < 2) {
            return;
        }
        // 取设计链末端一段方向：箭头落在终点附近，指向前进方向。
        Vec2d to = centerline.getLast();
        Vec2d from = null;
        for (int i = centerline.size() - 2; i >= 0; i--) {
            Vec2d candidate = centerline.get(i);
            if (candidate.distance(to) > 1e-4) {
                from = candidate;
                break;
            }
        }
        if (from == null) {
            return;
        }
        double dirX = to.x - from.x;
        double dirZ = to.y - from.y;
        double length = Math.hypot(dirX, dirZ);
        if (length < 1e-6) {
            return;
        }
        double ux = dirX / length;
        double uz = dirZ / length;
        float sizePx = state == RoadOverlayState.PRIMARY
            ? DIRECTION_ARROW_SIZE * 1.35f
            : DIRECTION_ARROW_SIZE;
        double shaft = camera.screenToWorldDistance(sizePx);
        double halfWidth = camera.screenToWorldDistance(sizePx * 0.45);
        double tipX = to.x + ux * shaft * 0.2;
        double tipZ = to.y + uz * shaft * 0.2;
        double baseX = tipX - ux * shaft;
        double baseZ = tipZ - uz * shaft;
        double orthoX = -uz * halfWidth;
        double orthoZ = ux * halfWidth;

        camera.worldToScreen(tipX, tipZ, scratchA);
        camera.worldToScreen(baseX + orthoX, baseZ + orthoZ, scratchB);
        camera.worldToScreen(baseX - orthoX, baseZ - orthoZ, scratchC);
        drawList.addTriangleFilled(
            scratchA[0], scratchA[1],
            scratchB[0], scratchB[1],
            scratchC[0], scratchC[1],
            directionArrowColor(state));
    }

    private static int directionArrowColor(RoadOverlayState state) {
        return switch (state) {
            case PRIMARY -> PluginUiColors.ACCENT_BLUE;
            case SELECTED, PICK_ACTIVE -> ImColor.rgba(96, 180, 255, 230);
            case WARNING -> PluginUiColors.WARNING;
            default -> ImColor.rgba(180, 200, 220, 200);
        };
    }

    private static void drawSolidSegment(
            ImDrawList drawList,
            CanvasCamera camera,
            Vec2d start,
            Vec2d end,
            int color,
            float thickness,
            float[] scratchA,
            float[] scratchB) {
        camera.worldToScreen(start.x, start.y, scratchA);
        camera.worldToScreen(end.x, end.y, scratchB);
        drawList.addLine(
            scratchA[0], scratchA[1],
            scratchB[0], scratchB[1],
            color,
            thickness);
    }

    /**
     * @param phase 沿折线累计的虚线相位（像素）；返回本段结束后的新相位
     */
    private static float drawDashedSegment(
            ImDrawList drawList,
            CanvasCamera camera,
            Vec2d start,
            Vec2d end,
            int color,
            float thickness,
            float phase,
            float[] scratchA,
            float[] scratchB) {
        camera.worldToScreen(start.x, start.y, scratchA);
        camera.worldToScreen(end.x, end.y, scratchB);
        float x1 = scratchA[0];
        float y1 = scratchA[1];
        float x2 = scratchB[0];
        float y2 = scratchB[1];
        float dx = x2 - x1;
        float dy = y2 - y1;
        float length = (float) Math.hypot(dx, dy);
        if (length < 0.5f) {
            return phase;
        }
        float ux = dx / length;
        float uy = dy / length;
        float period = DASH_ON + DASH_OFF;
        float cursor = 0f;
        float localPhase = phase;
        if (localPhase < 0f) {
            localPhase = 0f;
        }
        while (cursor < length) {
            float intoPeriod = localPhase % period;
            if (intoPeriod < 0f) {
                intoPeriod += period;
            }
            boolean onDash = intoPeriod < DASH_ON;
            float remainInState = onDash ? (DASH_ON - intoPeriod) : (period - intoPeriod);
            float step = Math.min(remainInState, length - cursor);
            if (onDash && step > 0.25f) {
                drawList.addLine(
                    x1 + ux * cursor,
                    y1 + uy * cursor,
                    x1 + ux * (cursor + step),
                    y1 + uy * (cursor + step),
                    color,
                    thickness);
            }
            cursor += step;
            localPhase += step;
        }
        return localPhase;
    }
}
