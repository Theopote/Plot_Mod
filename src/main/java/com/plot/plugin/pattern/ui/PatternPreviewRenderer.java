package com.plot.plugin.pattern.ui;

import com.plot.core.command.BlockRecord;
import com.plot.plugin.pattern.PatternGenerationResult;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.ImVec2;
import imgui.flag.ImGuiStyleVar;
import imgui.flag.ImGuiWindowFlags;
import net.minecraft.util.math.BlockPos;

import java.util.Map;

/** 生成 Tab 内的俯视图案预览。 */
public final class PatternPreviewRenderer {
    private static final float PLOT_INSET = 1f;
    private static final int COLOR_BACKGROUND = 0xFF20252A;
    private static final int PREVIEW_CANVAS_FLAGS =
        ImGuiWindowFlags.NoScrollbar | ImGuiWindowFlags.NoScrollWithMouse;

    private static int cachedResultIdentity;
    private static int cachedRecordCount;
    private static Bounds cachedBounds;
    private static int cachedBucketWidth;
    private static int cachedBucketHeight;
    private static PatternPreviewBuckets cachedBuckets;
    private static java.util.Map<Long, BlockRecord> cachedXzLookup;

    private static float zoom = 1.0f;
    private static float panX = 0.0f;
    private static float panY = 0.0f;

    private PatternPreviewRenderer() {
    }

    public static void resetView() {
        zoom = 1.0f;
        panX = 0.0f;
        panY = 0.0f;
    }

    public static void render(PatternGenerationResult result) {
        float width = Math.max(160f, ImGui.getContentRegionAvailX());
        float previewHeight = PatternOverviewRenderer.mapHeightForWidth(width);

        ImGui.pushStyleVar(ImGuiStyleVar.WindowPadding, 0f, 0f);
        try {
            renderPreviewChild(result, width, previewHeight);
        } finally {
            ImGui.popStyleVar();
        }
    }

    private static void renderPreviewChild(PatternGenerationResult result, float width, float previewHeight) {
        ImGui.beginChild(
            "##pattern_preview_area",
            width,
            previewHeight,
            true,
            PREVIEW_CANVAS_FLAGS);

        ImVec2 origin = ImGui.getCursorScreenPos();
        float contentWidth = ImGui.getContentRegionAvail().x;
        float contentHeight = ImGui.getContentRegionAvail().y;
        ImDrawList drawList = ImGui.getWindowDrawList();
        float plotX0 = origin.x + PLOT_INSET;
        float plotY0 = origin.y + PLOT_INSET;
        float plotX1 = origin.x + contentWidth - PLOT_INSET;
        float plotY1 = origin.y + contentHeight - PLOT_INSET;

        drawList.addRectFilled(plotX0, plotY0, plotX1, plotY1, COLOR_BACKGROUND);

        if (result == null || result.placementRecords.isEmpty()) {
            drawCenteredText(
                drawList,
                plotX0,
                plotY0,
                plotX1,
                plotY1,
                    PlotI18n.tr("plugin.pattern.preview_area_empty"));
            ImGui.dummy(contentWidth, contentHeight);
            ImGui.endChild();
            return;
        }

        int resultId = System.identityHashCode(result);
        int recordCount = result.placementRecords.size();
        Bounds bounds;
        if (cachedBounds != null && cachedResultIdentity == resultId && cachedRecordCount == recordCount) {
            bounds = cachedBounds;
        } else {
            bounds = Bounds.from(result.placementRecords);
            cachedResultIdentity = resultId;
            cachedRecordCount = recordCount;
            cachedBounds = bounds;
            cachedBuckets = null;
            cachedXzLookup = buildXzLookup(result.placementRecords);
            resetView();
        }

        // 交互式缩放 / 平移 / 双击复位
        ImGui.invisibleButton("##pattern_preview_interact", contentWidth, contentHeight);
        boolean hovered = ImGui.isItemHovered();
        if (hovered) {
            if (ImGui.isMouseDoubleClicked(0)) {
                resetView();
            } else {
                float wheel = ImGui.getIO().getMouseWheel();
                if (wheel != 0f) {
                    float factor = wheel > 0f ? 1.18f : (1f / 1.18f);
                    zoom = Math.clamp(zoom * factor, 1.0f, 16.0f);
                    if (zoom <= 1.01f) {
                        panX = 0f;
                        panY = 0f;
                    }
                    ImGui.getIO().setMouseWheel(0f);
                }
            }
        }
        if (ImGui.isItemActive() && ImGui.isMouseDragging(0) && zoom > 1.01f) {
            panX += ImGui.getIO().getMouseDeltaX();
            panY += ImGui.getIO().getMouseDeltaY();
        }

        float[] fitted = fitAspectRect(
            plotX0,
            plotY0,
            plotX1,
            plotY1,
            bounds.worldWidth() / (float) Math.max(1, bounds.worldDepth()));
        float baseW = fitted[2] - fitted[0];
        float baseH = fitted[3] - fitted[1];
        float cx = (fitted[0] + fitted[2]) * 0.5f + panX;
        float cy = (fitted[1] + fitted[3]) * 0.5f + panY;
        float scaledW = baseW * zoom;
        float scaledH = baseH * zoom;
        float drawX0 = cx - scaledW * 0.5f;
        float drawY0 = cy - scaledH * 0.5f;
        float drawX1 = cx + scaledW * 0.5f;
        float drawY1 = cy + scaledH * 0.5f;

        int screenW = Math.max(1, (int) Math.floor(Math.min(scaledW, (plotX1 - plotX0) * 4f)));
        int screenH = Math.max(1, (int) Math.floor(Math.min(scaledH, (plotY1 - plotY0) * 4f)));
        int worldW = bounds.worldWidth();
        int worldD = bounds.worldDepth();
        int bucketWidth = PatternPreviewRasterDraw.bucketWidth(screenW, worldW);
        int bucketHeight = PatternPreviewRasterDraw.bucketHeight(screenH, worldD);
        PatternPreviewBuckets buckets;
        if (cachedBuckets != null && cachedBucketWidth == bucketWidth && cachedBucketHeight == bucketHeight) {
            buckets = cachedBuckets;
        } else {
            buckets = PatternPreviewBucketMapper.aggregate(
                result.placementRecords,
                bounds,
                bucketWidth,
                bucketHeight);
            cachedBucketWidth = bucketWidth;
            cachedBucketHeight = bucketHeight;
            cachedBuckets = buckets;
        }

        drawList.pushClipRect(plotX0, plotY0, plotX1, plotY1, true);
        PatternPreviewRasterDraw.drawBuckets(drawList, buckets, drawX0, drawY0, drawX1, drawY1);

        // 高倍率显示 1:1 方块网格线
        float cellW = scaledW / Math.max(1, worldW);
        float cellH = scaledH / Math.max(1, worldD);
        if (cellW >= 6f && cellH >= 6f) {
            int firstCol = Math.max(0, (int) Math.floor((plotX0 - drawX0) / cellW));
            int lastCol = Math.min(worldW, (int) Math.ceil((plotX1 - drawX0) / cellW));
            for (int c = firstCol; c <= lastCol; c++) {
                float gx = drawX0 + c * cellW;
                drawList.addLine(gx, Math.max(plotY0, drawY0), gx, Math.min(plotY1, drawY1), 0x33FFFFFF, 1f);
            }
            int firstRow = Math.max(0, (int) Math.floor((plotY0 - drawY0) / cellH));
            int lastRow = Math.min(worldD, (int) Math.ceil((plotY1 - drawY0) / cellH));
            for (int r = firstRow; r <= lastRow; r++) {
                float gy = drawY0 + r * cellH;
                drawList.addLine(Math.max(plotX0, drawX0), gy, Math.min(plotX1, drawX1), gy, 0x33FFFFFF, 1f);
            }
        }
        drawList.popClipRect();

        // 悬停方块检查器
        if (hovered && cachedXzLookup != null) {
            float mx = ImGui.getIO().getMousePosX();
            float my = ImGui.getIO().getMousePosY();
            if (mx >= drawX0 && mx < drawX1 && my >= drawY0 && my < drawY1) {
                int wx = bounds.minX() + (int) Math.floor((mx - drawX0) / cellW);
                int wz = bounds.minZ() + (int) Math.floor((my - drawY0) / cellH);
                BlockRecord rec = cachedXzLookup.get(packXz(wx, wz));
                if (rec != null) {
                    String name = com.plot.ui.component.UIUtils.getBlockDisplayName(rec.newBlockId);
                    ImGui.setTooltip(name + "\n(" + rec.pos.getX() + ", " + rec.pos.getY() + ", " + rec.pos.getZ() + ")");
                }
            }
        }

        // 左下角缩放提示
        String hud = String.format(java.util.Locale.ROOT, PlotI18n.tr("plugin.pattern.preview_zoom_hint"), zoom * 100f);
        drawList.addText(plotX0 + 6f, plotY1 - ImGui.getFontSize() - 4f, 0xBBDDDDDD, hud);

        ImGui.endChild();
    }

    private static java.util.Map<Long, BlockRecord> buildXzLookup(Map<BlockPos, BlockRecord> records) {
        java.util.Map<Long, BlockRecord> map = new java.util.HashMap<>(records.size() * 2);
        for (Map.Entry<BlockPos, BlockRecord> entry : records.entrySet()) {
            BlockPos p = entry.getKey();
            map.put(packXz(p.getX(), p.getZ()), entry.getValue());
        }
        return map;
    }

    private static long packXz(int x, int z) {
        return (((long) x) << 32) | (z & 0xFFFFFFFFL);
    }

    private static float[] fitAspectRect(
            float x0,
            float y0,
            float x1,
            float y1,
            float contentAspect) {
        float boxW = x1 - x0;
        float boxH = y1 - y0;
        if (boxW <= 0f || boxH <= 0f || contentAspect <= 0f) {
            return new float[] {x0, y0, x1, y1};
        }
        float boxAspect = boxW / boxH;
        float drawW;
        float drawH;
        if (contentAspect > boxAspect) {
            drawW = boxW;
            drawH = boxW / contentAspect;
        } else {
            drawH = boxH;
            drawW = boxH * contentAspect;
        }
        float insetX = (boxW - drawW) * 0.5f;
        float insetY = (boxH - drawH) * 0.5f;
        return new float[] {x0 + insetX, y0 + insetY, x0 + insetX + drawW, y0 + insetY + drawH};
    }

    private static void drawCenteredText(
            ImDrawList drawList,
            float x0,
            float y0,
            float x1,
            float y1,
            String text) {
        ImVec2 textSize = ImGui.calcTextSize(text);
        float textX = x0 + Math.max(0f, (x1 - x0 - textSize.x) * 0.5f);
        float textY = y0 + Math.max(0f, (y1 - y0 - textSize.y) * 0.5f);
        drawList.addText(textX, textY, PluginUiColors.HINT_GRAY, text);
    }

    record Bounds(int minX, int maxX, int minZ, int maxZ) {

        static Bounds from(Map<BlockPos, BlockRecord> records) {
                int minX = Integer.MAX_VALUE;
                int maxX = Integer.MIN_VALUE;
                int minZ = Integer.MAX_VALUE;
                int maxZ = Integer.MIN_VALUE;
                for (BlockPos pos : records.keySet()) {
                    minX = Math.min(minX, pos.getX());
                    maxX = Math.max(maxX, pos.getX());
                    minZ = Math.min(minZ, pos.getZ());
                    maxZ = Math.max(maxZ, pos.getZ());
                }
                return new Bounds(minX, maxX, minZ, maxZ);
            }

            int worldWidth() {
                return maxX - minX + 1;
            }

            int worldDepth() {
                return maxZ - minZ + 1;
            }

            float width() {
                return worldWidth();
            }

            float depth() {
                return worldDepth();
            }
        }
}
