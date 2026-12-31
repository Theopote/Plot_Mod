package com.plot.plugin.bridge;

import com.plot.plugin.bridge.BridgeProject.Alignment;
import com.plot.plugin.bridge.BridgeProject.Design;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.component.UIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.ImVec2;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 桥梁总览平面图与单桥缩略图渲染器（参考道路列表概览体验）。
 */
final class BridgeOverviewRenderer {
    private static final float OVERVIEW_HEIGHT = 112f;
    /** Width/height ratio for list thumbs; height tracks the two text lines on the right. */
    private static final float THUMB_ASPECT = 1.4f;
    private static final float HIT_RADIUS_PX = 9f;

    private static final int GRID_COLOR = 0x1EFFFFFF;
    /** Unselected path — matches road overview edge gray. */
    private static final int UNSELECTED_COLOR = 0xFF909090;
    private static final int HOVER_COLOR = 0xFFC2DCFF;
    private static final int ENDPOINT_COLOR = 0xFFFFFFFF;
    private static final int PLACEHOLDER_COLOR = 0x558A96A8;
    /** Soft selected fill (road SELECTED corridor tint). */
    private static final int SELECTED_FILL = 0x304DA6FF;
    private static final float UNSELECTED_THICKNESS = 1.5f;
    private static final float SELECTED_THICKNESS = 2.5f;

    private BridgeOverviewRenderer() {
    }

    /** Name selectable + summary line — matches the bridge list text column. */
    static float listTextColumnHeight() {
        return ImGui.getFrameHeight()
            + ImGui.getStyle().getItemSpacingY()
            + ImGui.getTextLineHeight();
    }

    static float thumbnailWidth() {
        return Math.max(40f, thumbnailHeight() * THUMB_ASPECT);
    }

    static float thumbnailHeight() {
        return listTextColumnHeight();
    }

    static double bridgeLength(Design design) {
        if (design == null || design.alignment() == null) {
            return 0.0;
        }
        try {
            return BridgePath.constructionLength(design.alignment(), design.section().width());
        } catch (IllegalArgumentException ignored) {
            return design.alignment().length();
        }
    }

    /**
     * 渲染所有已设路径桥梁的平面总览图，支持悬停提示与点击切换。
     */
    static void renderOverviewMap(
            List<Design> bridges,
            UUID selectedId,
            boolean canSwitch,
            String disabledTip,
            Consumer<Design> onSelect) {
        if (bridges == null || bridges.isEmpty()) {
            return;
        }
        List<SampledBridge> sampled = new ArrayList<>();
        double minX = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;

        for (Design bridge : bridges) {
            List<BridgePath.Point> pts = sampleCenterline(bridge);
            if (pts.size() < 2) {
                continue;
            }
            sampled.add(new SampledBridge(bridge, pts));
            for (BridgePath.Point p : pts) {
                if (p.x() < minX) minX = p.x();
                if (p.x() > maxX) maxX = p.x();
                if (p.z() < minZ) minZ = p.z();
                if (p.z() > maxZ) maxZ = p.z();
            }
        }
        if (sampled.isEmpty()) {
            return;
        }

        float availW = Math.max(80f, ImGui.getContentRegionAvailX());
        ImVec2 origin = ImGui.getCursorScreenPos();
        ImDrawList draw = ImGui.getWindowDrawList();
        draw.addRectFilled(origin.x, origin.y, origin.x + availW, origin.y + OVERVIEW_HEIGHT, PluginUiColors.MAP_BG, 4f);

        // 细微背景参考网格
        float midX = origin.x + availW * 0.5f;
        float midY = origin.y + OVERVIEW_HEIGHT * 0.5f;
        draw.addLine(origin.x + 4f, midY, origin.x + availW - 4f, midY, GRID_COLOR, 1f);
        draw.addLine(midX, origin.y + 4f, midX, origin.y + OVERVIEW_HEIGHT - 4f, GRID_COLOR, 1f);

        float pad = 12f;
        double spanX = Math.max(10.0, maxX - minX);
        double spanZ = Math.max(10.0, maxZ - minZ);
        double scale = Math.min((availW - pad * 2f) / spanX, (OVERVIEW_HEIGHT - pad * 2f) / spanZ);
        double cx = (minX + maxX) * 0.5;
        double cz = (minZ + maxZ) * 0.5;

        ImGui.invisibleButton("##bridge_overview_canvas", availW, OVERVIEW_HEIGHT);
        boolean canvasHovered = ImGui.isItemHovered();
        boolean canvasClicked = ImGui.isItemClicked();
        float mouseX = ImGui.getIO().getMousePosX();
        float mouseY = ImGui.getIO().getMousePosY();

        Design hoveredBridge = null;
        float bestDistSq = HIT_RADIUS_PX * HIT_RADIUS_PX;
        if (canvasHovered) {
            for (SampledBridge sb : sampled) {
                float dSq = minDistanceSqToPolyline(sb.points, cx, cz, scale, midX, midY, mouseX, mouseY);
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    hoveredBridge = sb.design;
                }
            }
        }

        // 先画未选中桥梁，最后画选中桥梁确保置顶清晰
        for (SampledBridge sb : sampled) {
            if (sb.design.id().equals(selectedId)) {
                continue;
            }
            boolean isHover = hoveredBridge != null && sb.design.id().equals(hoveredBridge.id());
            float thickness = Math.clamp((float) (sb.design.section().width() * scale), 2.5f, 8f);
            drawPolyline(draw, sb.points, cx, cz, scale, midX, midY,
                isHover ? HOVER_COLOR : UNSELECTED_COLOR,
                isHover ? thickness + 1f : Math.max(thickness, UNSELECTED_THICKNESS), false);
        }
        for (SampledBridge sb : sampled) {
            if (!sb.design.id().equals(selectedId)) {
                continue;
            }
            float thickness = Math.clamp((float) (sb.design.section().width() * scale), 3.5f, 10f);
            drawPolyline(draw, sb.points, cx, cz, scale, midX, midY,
                PluginUiColors.ACCENT_BLUE, Math.max(thickness, SELECTED_THICKNESS), true);
        }

        draw.addRect(origin.x, origin.y, origin.x + availW, origin.y + OVERVIEW_HEIGHT, PluginUiColors.PANEL_BORDER, 4f);

        if (hoveredBridge != null) {
            String tip = hoveredBridge.name() + " · " + String.format(Locale.ROOT, "%.2fm", bridgeLength(hoveredBridge));
            if (!canSwitch && !hoveredBridge.id().equals(selectedId) && disabledTip != null) {
                tip += "\n" + disabledTip;
            }
            UIUtils.setTooltip(tip);
            if (canvasClicked && canSwitch && !hoveredBridge.id().equals(selectedId) && onSelect != null) {
                onSelect.accept(hoveredBridge);
            }
        } else if (canvasHovered) {
            UIUtils.setTooltip(PlotI18n.tr("plugin.bridge.overview_hint"));
        }
    }

    /**
     * 渲染单座桥梁的迷你平面缩略图；返回本帧是否被点击。
     */
    static boolean renderThumbnail(Design bridge, boolean selected, String idScope) {
        float thumbW = thumbnailWidth();
        float thumbH = thumbnailHeight();
        ImVec2 origin = ImGui.getCursorScreenPos();
        ImDrawList draw = ImGui.getWindowDrawList();
        // Road list thumbs: sharp rect, dark bg; selected adds soft accent fill + thicker blue border.
        draw.addRectFilled(origin.x, origin.y, origin.x + thumbW, origin.y + thumbH, PluginUiColors.MAP_BG, 0f);
        if (selected) {
            draw.addRectFilled(origin.x, origin.y, origin.x + thumbW, origin.y + thumbH, SELECTED_FILL, 0f);
        }

        List<BridgePath.Point> pts = sampleCenterline(bridge);
        if (pts.size() >= 2) {
            double minX = Double.POSITIVE_INFINITY;
            double maxX = Double.NEGATIVE_INFINITY;
            double minZ = Double.POSITIVE_INFINITY;
            double maxZ = Double.NEGATIVE_INFINITY;
            for (BridgePath.Point p : pts) {
                if (p.x() < minX) minX = p.x();
                if (p.x() > maxX) maxX = p.x();
                if (p.z() < minZ) minZ = p.z();
                if (p.z() > maxZ) maxZ = p.z();
            }
            float pad = Math.max(4f, thumbH * 0.12f);
            double spanX = Math.max(4.0, maxX - minX);
            double spanZ = Math.max(4.0, maxZ - minZ);
            double scale = Math.min((thumbW - pad * 2f) / spanX, (thumbH - pad * 2f) / spanZ);
            double cx = (minX + maxX) * 0.5;
            double cz = (minZ + maxZ) * 0.5;
            float midX = origin.x + thumbW * 0.5f;
            float midY = origin.y + thumbH * 0.5f;
            int color = selected ? PluginUiColors.ACCENT_BLUE : UNSELECTED_COLOR;
            drawPolyline(draw, pts, cx, cz, scale, midX, midY, color,
                selected ? SELECTED_THICKNESS : UNSELECTED_THICKNESS, selected);
        } else {
            float y = origin.y + thumbH * 0.5f;
            float inset = Math.max(6f, thumbW * 0.15f);
            draw.addLine(origin.x + inset, y, origin.x + thumbW - inset, y,
                selected ? PluginUiColors.ACCENT_BLUE : PLACEHOLDER_COLOR,
                selected ? SELECTED_THICKNESS : UNSELECTED_THICKNESS);
        }

        int border = selected ? PluginUiColors.ACCENT_BLUE : PluginUiColors.PANEL_BORDER;
        draw.addRect(origin.x, origin.y, origin.x + thumbW, origin.y + thumbH, border, 0f, 0, selected ? 2f : 1f);
        return ImGui.invisibleButton("##bridge_thumb_" + idScope, thumbW, thumbH);
    }

    private static List<BridgePath.Point> sampleCenterline(Design design) {
        if (design == null || design.alignment() == null) {
            return List.of();
        }
        Alignment a = design.alignment();
        try {
            List<BridgePath.Frame> frames = BridgePath.resolve(a, design.section().width()).frames();
            if (frames.size() >= 2) {
                List<BridgePath.Point> out = new ArrayList<>(frames.size());
                for (BridgePath.Frame f : frames) {
                    out.add(f.point());
                }
                return out;
            }
        } catch (IllegalArgumentException ignored) {
            // Fall back to raw control points when curve fillet is temporarily invalid.
        }
        List<BridgePath.Point> raw = new ArrayList<>();
        raw.add(new BridgePath.Point(a.x1(), a.z1()));
        if (a.shape() != null) {
            raw.addAll(a.shape().via());
        }
        raw.add(new BridgePath.Point(a.x2(), a.z2()));
        return raw;
    }

    private static void drawPolyline(
            ImDrawList draw,
            List<BridgePath.Point> pts,
            double cx,
            double cz,
            double scale,
            float midX,
            float midY,
            int color,
            float thickness,
            boolean drawEndpoints) {
        for (int i = 1; i < pts.size(); i++) {
            BridgePath.Point a = pts.get(i - 1);
            BridgePath.Point b = pts.get(i);
            float ax = (float) (midX + (a.x() - cx) * scale);
            float ay = (float) (midY + (a.z() - cz) * scale);
            float bx = (float) (midX + (b.x() - cx) * scale);
            float by = (float) (midY + (b.z() - cz) * scale);
            draw.addLine(ax, ay, bx, by, color, thickness);
        }
        if (drawEndpoints && pts.size() >= 2) {
            BridgePath.Point first = pts.getFirst();
            BridgePath.Point last = pts.getLast();
            draw.addCircleFilled((float) (midX + (first.x() - cx) * scale),
                (float) (midY + (first.z() - cz) * scale), 2.5f, ENDPOINT_COLOR);
            draw.addCircleFilled((float) (midX + (last.x() - cx) * scale),
                (float) (midY + (last.z() - cz) * scale), 2.5f, ENDPOINT_COLOR);
        }
    }

    private static float minDistanceSqToPolyline(
            List<BridgePath.Point> pts,
            double cx,
            double cz,
            double scale,
            float midX,
            float midY,
            float px,
            float py) {
        float best = Float.POSITIVE_INFINITY;
        for (int i = 1; i < pts.size(); i++) {
            BridgePath.Point a = pts.get(i - 1);
            BridgePath.Point b = pts.get(i);
            float ax = (float) (midX + (a.x() - cx) * scale);
            float ay = (float) (midY + (a.z() - cz) * scale);
            float bx = (float) (midX + (b.x() - cx) * scale);
            float by = (float) (midY + (b.z() - cz) * scale);
            float dx = bx - ax;
            float dy = by - ay;
            float lenSq = dx * dx + dy * dy;
            float t = lenSq > 1e-6f ? Math.clamp(((px - ax) * dx + (py - ay) * dy) / lenSq, 0f, 1f) : 0f;
            float projX = ax + t * dx;
            float projY = ay + t * dy;
            float distSq = (px - projX) * (px - projX) + (py - projY) * (py - projY);
            if (distSq < best) {
                best = distSq;
            }
        }
        return best;
    }

    private record SampledBridge(Design design, List<BridgePath.Point> points) {
    }
}
