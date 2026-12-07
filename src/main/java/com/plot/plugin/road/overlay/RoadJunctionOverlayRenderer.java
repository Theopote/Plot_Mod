package com.plot.plugin.road.overlay;

import com.plot.api.geometry.Vec2d;
import com.plot.ui.canvas.CanvasCamera;
import imgui.ImDrawList;

import java.util.List;

/** 交叉点画布标记与选中路缘圆弧预览渲染。 */
public final class RoadJunctionOverlayRenderer {
    private static final float MARKER_RADIUS = 6f;
    private static final int COLOR_FILLET_BORDER = 0xFF48C9A0;
    private static final float MARKER_CULL_MARGIN_PX = 24f;

    private RoadJunctionOverlayRenderer() {
    }

    public static void render(
            ImDrawList drawList,
            CanvasCamera camera,
            List<RoadJunctionOverlayEntry> entries) {
        render(drawList, camera, entries, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
            Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
    }

    public static void render(
            ImDrawList drawList,
            CanvasCamera camera,
            List<RoadJunctionOverlayEntry> entries,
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
        for (RoadJunctionOverlayEntry entry : entries) {
            renderEntry(drawList, camera, entry, useCulling,
                clipMinX, clipMinY, clipMaxX, clipMaxY, scratchA, scratchB);
        }
    }

    private static void renderEntry(
            ImDrawList drawList,
            CanvasCamera camera,
            RoadJunctionOverlayEntry entry,
            boolean useCulling,
            float clipMinX,
            float clipMinY,
            float clipMaxX,
            float clipMaxY,
            float[] scratchA,
            float[] scratchB) {
        // 圆角预览只画路缘圆弧；不画锐角参考多边形（淡色折线会显得杂乱）。
        if (!entry.filletArcs().isEmpty()) {
            renderFilletPreview(drawList, camera, entry, useCulling,
                clipMinX, clipMinY, clipMaxX, clipMaxY, scratchA, scratchB);
        }
        Vec2d pos = entry.position();
        camera.worldToScreen(pos.x, pos.y, scratchA);
        float x = scratchA[0];
        float y = scratchA[1];
        if (useCulling && (x < clipMinX - MARKER_CULL_MARGIN_PX
                || x > clipMaxX + MARKER_CULL_MARGIN_PX
                || y < clipMinY - MARKER_CULL_MARGIN_PX
                || y > clipMaxY + MARKER_CULL_MARGIN_PX)) {
            return;
        }
        RoadJunctionOverlayKind kind = entry.selected()
            ? RoadJunctionOverlayKind.SELECTED
            : entry.kind();
        int color = kind.markerColor();
        float radius = entry.selected() ? MARKER_RADIUS + 2f : MARKER_RADIUS;
        switch (kind) {
            case GRADE_SEPARATED -> drawDiamond(drawList, x, y, radius, color);
            case COMPLEX, WARNING -> drawSquare(drawList, x, y, radius, color);
            case AT_GRADE -> drawList.addCircle(x, y, radius, color, 16, 2f);
            default -> drawList.addCircleFilled(x, y, radius, color);
        }
        if (entry.selected()) {
            drawList.addCircle(x, y, radius + 3f, 0xFFFFFFFF, 16, 1.5f);
        }
    }

    private static void renderFilletPreview(
            ImDrawList drawList,
            CanvasCamera camera,
            RoadJunctionOverlayEntry entry,
            boolean useCulling,
            float clipMinX,
            float clipMinY,
            float clipMaxX,
            float clipMaxY,
            float[] scratchA,
            float[] scratchB) {
        for (List<Vec2d> arc : entry.filletArcs()) {
            if (arc == null || arc.size() < 2) {
                continue;
            }
            for (int i = 0; i < arc.size() - 1; i++) {
                Vec2d a = arc.get(i);
                Vec2d b = arc.get(i + 1);
                camera.worldToScreen(a.x, a.y, scratchA);
                camera.worldToScreen(b.x, b.y, scratchB);
                if (useCulling
                        && Math.max(scratchA[0], scratchB[0]) < clipMinX - MARKER_CULL_MARGIN_PX
                        || (useCulling && Math.min(scratchA[0], scratchB[0]) > clipMaxX + MARKER_CULL_MARGIN_PX)
                        || (useCulling && Math.max(scratchA[1], scratchB[1]) < clipMinY - MARKER_CULL_MARGIN_PX)
                        || (useCulling && Math.min(scratchA[1], scratchB[1]) > clipMaxY + MARKER_CULL_MARGIN_PX)) {
                    continue;
                }
                drawList.addLine(
                    scratchA[0], scratchA[1],
                    scratchB[0], scratchB[1],
                    COLOR_FILLET_BORDER, 2.0f);
            }
        }
    }

    private static void drawDiamond(ImDrawList drawList, float x, float y, float radius, int color) {
        drawList.addQuadFilled(
            x, y - radius,
            x + radius, y,
            x, y + radius,
            x - radius, y,
            color);
    }

    private static void drawSquare(ImDrawList drawList, float x, float y, float radius, int color) {
        drawList.addRectFilled(x - radius, y - radius, x + radius, y + radius, color);
    }
}
