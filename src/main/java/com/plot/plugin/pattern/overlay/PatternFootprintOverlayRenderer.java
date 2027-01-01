package com.plot.plugin.pattern.overlay;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.polygon.PolygonTriangulator;
import com.plot.core.model.Shape;
import com.plot.plugin.pattern.PatternGeometryUtils;
import com.plot.plugin.pattern.model.PatternFootprint;
import com.plot.plugin.pattern.model.PatternProject;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.canvas.CanvasCamera;
import imgui.ImColor;
import imgui.ImDrawList;
import imgui.ImVec2;

import java.util.Collection;
import java.util.List;

/** 图案生成器画布范围区域叠加层渲染（已认领区域、孔洞、选中高亮及拾取候选范围）。 */
public final class PatternFootprintOverlayRenderer {
    private static final float DASH_ON = 7f;
    private static final float DASH_OFF = 5f;
    private static final float PRIMARY_MARKER_RADIUS = 5.5f;

    private static final int FILL_UNSELECTED = ImColor.rgba(96, 172, 232, 34);
    private static final int OUTLINE_UNSELECTED = ImColor.rgba(120, 188, 240, 195);
    private static final int FILL_SELECTED = ImColor.rgba(77, 166, 255, 58);
    private static final int OUTLINE_SELECTED = ImColor.rgba(96, 184, 255, 235);
    private static final int FILL_PRIMARY = ImColor.rgba(77, 166, 255, 78);
    private static final int OUTLINE_PRIMARY = PluginUiColors.ACCENT_BLUE;
    private static final int HOLE_OUTLINE = ImColor.rgba(255, 176, 96, 210);
    private static final int FILL_PICK_CANDIDATE = ImColor.rgba(110, 225, 170, 52);
    private static final int OUTLINE_PICK_CANDIDATE = ImColor.rgba(110, 235, 175, 235);
    private static final int LABEL_BG = ImColor.rgba(20, 24, 30, 190);
    private static final int LABEL_TEXT = ImColor.rgba(240, 246, 255, 255);

    private PatternFootprintOverlayRenderer() {
    }

    public static void render(
            ImDrawList drawList,
            CanvasCamera camera,
            PatternProject project,
            Collection<String> selectedIds,
            String primaryId,
            List<Shape> pickCandidateShapes) {
        if (drawList == null || camera == null) {
            return;
        }
        if (project != null) {
            // 先画未选中，再画多选，最后画主选中，保证主选边框不被遮挡
            for (PatternFootprint fp : project.getFootprints().values()) {
                boolean isPrimary = fp.getId().equals(primaryId);
                boolean isSelected = selectedIds != null && selectedIds.contains(fp.getId());
                if (!isPrimary && !isSelected) {
                    renderFootprint(drawList, camera, fp, false, false);
                }
            }
            for (PatternFootprint fp : project.getFootprints().values()) {
                boolean isPrimary = fp.getId().equals(primaryId);
                boolean isSelected = selectedIds != null && selectedIds.contains(fp.getId());
                if (!isPrimary && isSelected) {
                    renderFootprint(drawList, camera, fp, true, false);
                }
            }
            if (primaryId != null && !primaryId.isBlank()) {
                PatternFootprint primary = project.getFootprint(primaryId);
                if (primary != null) {
                    renderFootprint(drawList, camera, primary, true, true);
                }
            }
        }
        if (pickCandidateShapes != null && !pickCandidateShapes.isEmpty()) {
            for (Shape shape : pickCandidateShapes) {
                List<Vec2d> pts = PatternGeometryUtils.extractRegionPoints(shape);
                if (pts.size() < 3) {
                    continue;
                }
                renderFill(drawList, camera, pts, FILL_PICK_CANDIDATE);
                renderOutline(drawList, camera, pts, OUTLINE_PICK_CANDIDATE, 2.2f, true);
            }
        }
    }

    private static void renderFootprint(
            ImDrawList drawList,
            CanvasCamera camera,
            PatternFootprint footprint,
            boolean selected,
            boolean primary) {
        List<Vec2d> outer = footprint.getOuterPoints();
        if (outer.size() < 3) {
            return;
        }
        int fillColor = primary ? FILL_PRIMARY : (selected ? FILL_SELECTED : FILL_UNSELECTED);
        int outlineColor = primary ? OUTLINE_PRIMARY : (selected ? OUTLINE_SELECTED : OUTLINE_UNSELECTED);
        float thickness = primary ? 2.8f : (selected ? 2.2f : 1.6f);

        renderFill(drawList, camera, outer, fillColor);
        renderOutline(drawList, camera, outer, outlineColor, thickness, false);
        for (List<Vec2d> hole : footprint.getHoles()) {
            if (hole != null && hole.size() >= 3) {
                renderOutline(drawList, camera, hole, HOLE_OUTLINE, 1.8f, true);
            }
        }
        if (primary) {
            Vec2d centroid = footprint.computeCentroid();
            renderPrimaryMarkerAndLabel(drawList, camera, centroid, footprint.getName());
        }
    }

    private static void renderFill(
            ImDrawList drawList,
            CanvasCamera camera,
            List<Vec2d> points,
            int fillColor) {
        if ((fillColor >>> 24) == 0) {
            return;
        }
        PolygonTriangulator.TriangulationResult triangulation = PolygonTriangulator.triangulate(points);
        if (!triangulation.success()) {
            return;
        }
        for (PolygonTriangulator.Triangle triangle : triangulation.triangles()) {
            Vec2d screenA = camera.worldToScreen(points.get(triangle.i0()));
            Vec2d screenB = camera.worldToScreen(points.get(triangle.i1()));
            Vec2d screenC = camera.worldToScreen(points.get(triangle.i2()));
            drawList.addTriangleFilled(
                (float) screenA.x, (float) screenA.y,
                (float) screenB.x, (float) screenB.y,
                (float) screenC.x, (float) screenC.y,
                fillColor);
        }
    }

    private static void renderOutline(
            ImDrawList drawList,
            CanvasCamera camera,
            List<Vec2d> points,
            int color,
            float thickness,
            boolean dashed) {
        int count = points.size();
        for (int i = 0; i < count; i++) {
            Vec2d start = points.get(i);
            Vec2d end = points.get((i + 1) % count);
            if (dashed) {
                drawDashedSegment(drawList, camera, start, end, color, thickness);
            } else {
                Vec2d s = camera.worldToScreen(start);
                Vec2d e = camera.worldToScreen(end);
                drawList.addLine((float) s.x, (float) s.y, (float) e.x, (float) e.y, color, thickness);
            }
        }
    }

    private static void drawDashedSegment(
            ImDrawList drawList,
            CanvasCamera camera,
            Vec2d start,
            Vec2d end,
            int color,
            float thickness) {
        Vec2d screenStart = camera.worldToScreen(start);
        Vec2d screenEnd = camera.worldToScreen(end);
        float x1 = (float) screenStart.x;
        float y1 = (float) screenStart.y;
        float x2 = (float) screenEnd.x;
        float y2 = (float) screenEnd.y;
        float dx = x2 - x1;
        float dy = y2 - y1;
        float length = (float) Math.hypot(dx, dy);
        if (length < 1f) {
            return;
        }
        float ux = dx / length;
        float uy = dy / length;
        float cursor = 0f;
        while (cursor < length) {
            float segEnd = Math.min(cursor + DASH_ON, length);
            drawList.addLine(
                x1 + ux * cursor, y1 + uy * cursor,
                x1 + ux * segEnd, y1 + uy * segEnd,
                color, thickness);
            cursor += DASH_ON + DASH_OFF;
        }
    }

    private static void renderPrimaryMarkerAndLabel(
            ImDrawList drawList,
            CanvasCamera camera,
            Vec2d centroid,
            String name) {
        Vec2d screen = camera.worldToScreen(centroid);
        float x = (float) screen.x;
        float y = (float) screen.y;
        float r = PRIMARY_MARKER_RADIUS;
        ImVec2 top = new ImVec2(x, y - r);
        ImVec2 left = new ImVec2(x - r * 0.85f, y + r * 0.65f);
        ImVec2 right = new ImVec2(x + r * 0.85f, y + r * 0.65f);
        drawList.addTriangleFilled(top.x, top.y, left.x, left.y, right.x, right.y, PluginUiColors.ACCENT_BLUE);
        drawList.addTriangle(top.x, top.y, left.x, left.y, right.x, right.y, PluginUiColors.RING_DARK, 1.6f);

        if (name != null && !name.isBlank()) {
            ImVec2 textSize = imgui.ImGui.calcTextSize(name);
            float lx = x - textSize.x * 0.5f;
            float ly = y + r + 4f;
            drawList.addRectFilled(lx - 4f, ly - 2f, lx + textSize.x + 4f, ly + textSize.y + 2f, LABEL_BG, 3f);
            drawList.addText(lx, ly, LABEL_TEXT, name);
        }
    }
}
