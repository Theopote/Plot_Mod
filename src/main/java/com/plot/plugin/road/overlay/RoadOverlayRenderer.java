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

import java.util.List;

/** 道路走廊画布叠加层渲染（L1/L2，与 Ghost Block 预览无关）。 */
public final class RoadOverlayRenderer {
    private static final float DASH_ON = 7f;
    private static final float DASH_OFF = 5f;
    private static final float DIRECTION_ARROW_SIZE = 8f;
    /** 超长走廊跳过填充三角化，避免耳切法 O(n²) 卡死主线程。 */
    private static final int MAX_FILL_VERTICES = 512;

    private RoadOverlayRenderer() {
    }

    public static void render(ImDrawList drawList, CanvasCamera camera, List<RoadOverlayEntry> entries) {
        if (drawList == null || camera == null || entries == null || entries.isEmpty()) {
            return;
        }
        for (RoadOverlayEntry entry : entries) {
            renderEntry(drawList, camera, entry);
        }
    }

    private static void renderEntry(ImDrawList drawList, CanvasCamera camera, RoadOverlayEntry entry) {
        RoadCorridorGeometry corridor = entry.corridorGeometry();
        if (corridor == null) {
            return;
        }
        RoadOverlayStyle style = RoadOverlayStyle.forState(entry.state());
        renderFill(drawList, camera, corridor, style.fillColor());
        renderCorridorOutlines(drawList, camera, corridor, style);
        if (entry.hasSlopeBatterOverlay()) {
            // Outer slope envelope is an auxiliary dashed ring; do not widen pavement fill/outline.
            renderCorridorOutlines(drawList, camera, entry.slopeBatterGeometry(), RoadOverlayStyle.slopeBatter());
        }
        if (style.drawCenterline() || corridor.primaryFillContour().isEmpty()) {
            renderCenterline(drawList, camera, entry.centerlinePoints(), style.outlineColor());
            renderSpiralHighlights(drawList, camera, entry.spiralHighlightSegments());
        }
        // 每条路径在设计链终点画方向箭头，便于识别桩号/左右侧前进方向。
        renderDirectionArrow(drawList, camera, entry.centerlinePoints(), entry.state());
        if (entry.state() == RoadOverlayState.PRIMARY && entry.profileSeamPosition() != null) {
            renderProfileSeamMarker(drawList, camera, entry.profileSeamPosition());
        }
    }

    private static void renderSpiralHighlights(
            ImDrawList drawList,
            CanvasCamera camera,
            List<List<Vec2d>> segments) {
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
                drawSolidSegment(drawList, camera, segment.get(i), segment.get(i + 1), color, 2.2f);
            }
        }
    }

    private static void renderProfileSeamMarker(ImDrawList drawList, CanvasCamera camera, Vec2d worldPosition) {
        Vec2d screen = camera.worldToScreen(worldPosition);
        float half = 6f;
        float x = (float) screen.x;
        float y = (float) screen.y;
        int color = PluginUiColors.WARNING_STRONG;
        drawList.addLine(x - half, y - half, x + half, y + half, color, 2f);
        drawList.addLine(x - half, y + half, x + half, y - half, color, 2f);
    }

    private static void renderFill(
            ImDrawList drawList,
            CanvasCamera camera,
            RoadCorridorGeometry corridor,
            int fillColor) {
        if ((fillColor >>> 24) == 0 || corridor.warnings().contains("fill_self_intersection")) {
            return;
        }
        List<Vec2d> vertices;
        PolygonTriangulator.TriangulationResult triangulation;
        if (!corridor.holes().isEmpty()) {
            if (corridor.fillContours().stream().mapToInt(List::size).sum() > MAX_FILL_VERTICES) {
                return;
            }
            RegionTriangulator.BridgedPolygon bridged =
                RegionTriangulator.bridgeAllHoles(corridor.outerContour(), corridor.holes());
            if (bridged == null) {
                return;
            }
            vertices = bridged.vertices();
        } else {
            vertices = corridor.primaryFillContour();
        }
        if (vertices.size() > MAX_FILL_VERTICES) {
            return;
        }
        triangulation = PolygonTriangulator.triangulate(vertices);
        if (!triangulation.success()) {
            return;
        }
        for (PolygonTriangulator.Triangle triangle : triangulation.triangles()) {
            if (triangle.i0() >= vertices.size()
                    || triangle.i1() >= vertices.size()
                    || triangle.i2() >= vertices.size()) {
                continue;
            }
            Vec2d a = vertices.get(triangle.i0());
            Vec2d b = vertices.get(triangle.i1());
            Vec2d c = vertices.get(triangle.i2());
            Vec2d screenA = camera.worldToScreen(a);
            Vec2d screenB = camera.worldToScreen(b);
            Vec2d screenC = camera.worldToScreen(c);
            drawList.addTriangleFilled(
                (float) screenA.x,
                (float) screenA.y,
                (float) screenB.x,
                (float) screenB.y,
                (float) screenC.x,
                (float) screenC.y,
                fillColor);
        }
    }

    private static void renderCorridorOutlines(
            ImDrawList drawList,
            CanvasCamera camera,
            RoadCorridorGeometry corridor,
            RoadOverlayStyle style) {
        if (!corridor.holes().isEmpty()) {
            for (List<Vec2d> contour : corridor.fillContours()) {
                renderPolylineOutline(drawList, camera, contour, style, true);
            }
            return;
        }
        List<Vec2d> fill = corridor.primaryFillContour();
        if (fill.isEmpty()) {
            return;
        }
        // 锐角自叠时闭合填充轮廓会画出领结交叉线；改为左右边界 + 端帽。
        if (PolygonValidator.hasSelfIntersection(fill)
                && corridor.leftBoundary().size() >= 2
                && corridor.rightBoundary().size() >= 2) {
            renderPolylineOutline(drawList, camera, corridor.leftBoundary(), style, false);
            renderPolylineOutline(drawList, camera, corridor.rightBoundary(), style, false);
            renderPolylineOutline(drawList, camera, List.of(
                corridor.leftBoundary().getFirst(),
                corridor.rightBoundary().getFirst()), style, false);
            renderPolylineOutline(drawList, camera, List.of(
                corridor.leftBoundary().getLast(),
                corridor.rightBoundary().getLast()), style, false);
            return;
        }
        renderPolylineOutline(drawList, camera, fill, style, true);
    }

    private static void renderPolylineOutline(
            ImDrawList drawList,
            CanvasCamera camera,
            List<Vec2d> points,
            RoadOverlayStyle style,
            boolean closed) {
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
                    style.outlineColor(), style.outlineThickness(), dashPhase);
            } else {
                drawSolidSegment(drawList, camera, start, end, style.outlineColor(), style.outlineThickness());
            }
        }
    }

    private static void renderCenterline(
            ImDrawList drawList,
            CanvasCamera camera,
            List<Vec2d> centerline,
            int color) {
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
                dashPhase);
        }
    }

    private static void renderDirectionArrow(
            ImDrawList drawList,
            CanvasCamera camera,
            List<Vec2d> centerline,
            RoadOverlayState state) {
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
        Vec2d dir = to.subtract(from);
        double length = dir.length();
        if (length < 1e-6) {
            return;
        }
        Vec2d unit = dir.multiply(1.0 / length);
        float sizePx = state == RoadOverlayState.PRIMARY
            ? DIRECTION_ARROW_SIZE * 1.35f
            : DIRECTION_ARROW_SIZE;
        double shaft = camera.screenToWorldDistance(sizePx);
        double halfWidth = camera.screenToWorldDistance(sizePx * 0.45);
        Vec2d tip = to.add(unit.multiply(shaft * 0.2));
        Vec2d base = tip.subtract(unit.multiply(shaft));
        Vec2d ortho = new Vec2d(-unit.y, unit.x).multiply(halfWidth);
        Vec2d left = base.add(ortho);
        Vec2d right = base.subtract(ortho);

        Vec2d screenTip = camera.worldToScreen(tip);
        Vec2d screenLeft = camera.worldToScreen(left);
        Vec2d screenRight = camera.worldToScreen(right);
        drawList.addTriangleFilled(
            (float) screenTip.x,
            (float) screenTip.y,
            (float) screenLeft.x,
            (float) screenLeft.y,
            (float) screenRight.x,
            (float) screenRight.y,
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
            float thickness) {
        Vec2d screenStart = camera.worldToScreen(start);
        Vec2d screenEnd = camera.worldToScreen(end);
        drawList.addLine(
            (float) screenStart.x,
            (float) screenStart.y,
            (float) screenEnd.x,
            (float) screenEnd.y,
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
            float phase) {
        Vec2d screenStart = camera.worldToScreen(start);
        Vec2d screenEnd = camera.worldToScreen(end);
        float x1 = (float) screenStart.x;
        float y1 = (float) screenStart.y;
        float x2 = (float) screenEnd.x;
        float y2 = (float) screenEnd.y;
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
