package com.plot.plugin.earthwork;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.ICoordinateService;
import com.plot.api.world.WorldProjectionSnapshot;
import com.plot.plugin.earthwork.solver.EarthworkSectionProfile;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.canvas.CanvasCamera;
import imgui.ImDrawList;

/**
 * 在画布上叠加剖面截线：建筑平面图式剖切标头 + 指向看向侧的三角。
 */
public final class EarthworkSectionProfileCanvasRenderer {

    private static final int LINE_COLOR_SELECTED = 0xFF00D7FF; // amber ABGR
    private static final int LINE_COLOR_OTHER = 0x8800D7FF; // semi-transparent
    private static final float LINE_THICKNESS_SELECTED = 2.5f;
    private static final float LINE_THICKNESS_OTHER = 1.4f;
    private static final float HEAD_THICKNESS_SELECTED = 3.5f;
    private static final float HEAD_THICKNESS_OTHER = 2.2f;
    private static final float HEAD_LENGTH = 14f;
    private static final float TRI_SIZE = 9f;

    private static final int LABEL_BG_COLOR = 0xCC181B22;
    private static final int HOVER_DOT_COLOR = 0xFFFFFF66; // bright cyan-yellow ABGR
    private static final int HOVER_RING_COLOR = 0xFFFFFFFF;

    private EarthworkSectionProfileCanvasRenderer() {
    }

    public static void render(
            ImDrawList drawList,
            CanvasCamera camera,
            EarthworkSectionProfile profile,
            ICoordinateService coordinates) {
        render(drawList, camera, profile, coordinates, true, null);
    }

    public static void render(
            ImDrawList drawList,
            CanvasCamera camera,
            EarthworkSectionProfile profile,
            ICoordinateService coordinates,
            boolean selected) {
        render(drawList, camera, profile, coordinates, selected, null);
    }

    public static void render(
            ImDrawList drawList,
            CanvasCamera camera,
            EarthworkSectionProfile profile,
            ICoordinateService coordinates,
            boolean selected,
            double[] hoveredWorldXZ) {
        if (drawList == null || camera == null || profile == null || !profile.hasDrawableCutLine()) {
            return;
        }
        WorldProjectionSnapshot projection = captureProjectionOnce(coordinates);
        EarthworkSectionProfile.SectionCutLine line = profile.sectionCutLine();
        Vec2d startCanvas = worldToCanvas(line.startWorldX(), line.startWorldZ(), projection);
        Vec2d endCanvas = worldToCanvas(line.endWorldX(), line.endWorldZ(), projection);
        if (startCanvas == null || endCanvas == null) {
            return;
        }
        Vec2d screenStart = camera.worldToScreen(startCanvas);
        Vec2d screenEnd = camera.worldToScreen(endCanvas);
        float x0 = (float) screenStart.x;
        float y0 = (float) screenStart.y;
        float x1 = (float) screenEnd.x;
        float y1 = (float) screenEnd.y;
        float dx = x1 - x0;
        float dy = y1 - y0;
        float len = (float) Math.hypot(dx, dy);
        if (len < 1e-3f) {
            return;
        }
        float ux = dx / len;
        float uy = dy / len;

        // 看向法向：世界 → 画布差分再投到屏幕，避免仅用屏幕旋转近似
        Vec2d midWorld = new Vec2d(
            (line.startWorldX() + line.endWorldX()) * 0.5,
            (line.startWorldZ() + line.endWorldZ()) * 0.5);
        Vec2d viewTipWorld = new Vec2d(
            midWorld.x + line.viewNx(),
            midWorld.y + line.viewNz());
        Vec2d midCanvasPos = worldToCanvas(midWorld.x, midWorld.y, projection);
        Vec2d tipCanvas = worldToCanvas(viewTipWorld.x, viewTipWorld.y, projection);
        float vnx;
        float vny;
        if (midCanvasPos != null && tipCanvas != null) {
            Vec2d midScreen = camera.worldToScreen(midCanvasPos);
            Vec2d tipScreen = camera.worldToScreen(tipCanvas);
            float vx = (float) (tipScreen.x - midScreen.x);
            float vy = (float) (tipScreen.y - midScreen.y);
            float vlen = (float) Math.hypot(vx, vy);
            if (vlen > 1e-3f) {
                vnx = vx / vlen;
                vny = vy / vlen;
            } else {
                vnx = -uy;
                vny = ux;
            }
        } else {
            vnx = -uy;
            vny = ux;
        }

        int color = selected ? LINE_COLOR_SELECTED : LINE_COLOR_OTHER;
        float lineThickness = selected ? LINE_THICKNESS_SELECTED : LINE_THICKNESS_OTHER;
        float headThickness = selected ? HEAD_THICKNESS_SELECTED : HEAD_THICKNESS_OTHER;
        float headLen = selected ? HEAD_LENGTH : HEAD_LENGTH * 0.75f;
        float triSize = selected ? TRI_SIZE : TRI_SIZE * 0.7f;

        drawList.addLine(x0, y0, x1, y1, color, lineThickness);
        drawSectionHead(drawList, x0, y0, ux, uy, vnx, vny, color, headThickness, headLen);
        drawSectionHead(drawList, x1, y1, -ux, -uy, vnx, vny, color, headThickness, headLen);
        drawViewTriangle(
            drawList, x0 + ux * headLen * 0.55f, y0 + uy * headLen * 0.55f, vnx, vny, color, triSize);
        drawViewTriangle(
            drawList, x1 - ux * headLen * 0.55f, y1 - uy * headLen * 0.55f, vnx, vny, color, triSize);

        // 标注 A / A'：与剖面图左右端严格一致（翻转看向后 A/A' 对调）
        if (selected && len >= 24f) {
            boolean flipped = profile.viewSign() < 0;
            String startLabel = flipped ? "A'" : "A";
            String endLabel = flipped ? "A" : "A'";
            drawEndpointTag(drawList, x0 - ux * 12f, y0 - uy * 12f, startLabel, color);
            drawEndpointTag(drawList, x1 + ux * 12f, y1 + uy * 12f, endLabel, color);
        }

        // 剖面图悬停点在画布剖切线上的联动指示圆点
        if (hoveredWorldXZ != null && hoveredWorldXZ.length >= 2
                && Double.isFinite(hoveredWorldXZ[0]) && Double.isFinite(hoveredWorldXZ[1])) {
            Vec2d hoverCanvas = worldToCanvas(hoveredWorldXZ[0], hoveredWorldXZ[1], projection);
            if (hoverCanvas != null) {
                Vec2d hoverScreen = camera.worldToScreen(hoverCanvas);
                float hx = (float) hoverScreen.x;
                float hy = (float) hoverScreen.y;
                drawList.addCircleFilled(hx, hy, 5.0f, HOVER_DOT_COLOR);
                drawList.addCircle(hx, hy, 5.5f, PluginUiColors.RING_DARK, 16, 1.6f);
                drawList.addCircle(hx, hy, 8.5f, HOVER_RING_COLOR, 16, 1.4f);
            }
        }
    }

    private static void drawEndpointTag(
            ImDrawList drawList, float cx, float cy, String text, int color) {
        imgui.ImVec2 size = imgui.ImGui.calcTextSize(text);
        float padX = 4f;
        float padY = 1.5f;
        float bx0 = cx - size.x * 0.5f - padX;
        float by0 = cy - size.y * 0.5f - padY;
        float bx1 = cx + size.x * 0.5f + padX;
        float by1 = cy + size.y * 0.5f + padY;
        drawList.addRectFilled(bx0, by0, bx1, by1, LABEL_BG_COLOR, 3f);
        drawList.addRect(bx0, by0, bx1, by1, color, 3f);
        drawList.addText(cx - size.x * 0.5f, cy - size.y * 0.5f, color, text);
    }

    private static void drawSectionHead(
            ImDrawList drawList,
            float ex,
            float ey,
            float inwardUx,
            float inwardUy,
            float vnx,
            float vny,
            int color,
            float thickness,
            float headLen) {
        float hx = ex + inwardUx * headLen;
        float hy = ey + inwardUy * headLen;
        drawList.addLine(ex, ey, hx, hy, color, thickness);
        drawList.addLine(
            ex,
            ey,
            ex + vnx * (headLen * 0.55f),
            ey + vny * (headLen * 0.55f),
            color,
            thickness);
        drawList.addCircleFilled(ex, ey, 2.2f, color);
        drawList.addCircle(ex, ey, 2.2f, PluginUiColors.RING_DARK, 0, 1.0f);
    }

    private static void drawViewTriangle(
            ImDrawList drawList,
            float baseX,
            float baseY,
            float vnx,
            float vny,
            int color,
            float triSize) {
        float tipX = baseX + vnx * triSize;
        float tipY = baseY + vny * triSize;
        float px = -vny;
        float py = vnx;
        float half = triSize * 0.45f;
        drawList.addTriangleFilled(
            tipX,
            tipY,
            baseX + px * half,
            baseY + py * half,
            baseX - px * half,
            baseY - py * half,
            color);
    }

    private static WorldProjectionSnapshot captureProjectionOnce(ICoordinateService coordinates) {
        if (coordinates == null) {
            return null;
        }
        try {
            WorldProjectionSnapshot projection = coordinates.captureProjection();
            return projection != null && projection.isValid() ? projection : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Vec2d worldToCanvas(double worldX, double worldZ, WorldProjectionSnapshot projection) {
        if (projection != null) {
            return projection.toCanvas(new Vec2d(worldX, worldZ));
        }
        return new Vec2d(worldX, worldZ);
    }
}
