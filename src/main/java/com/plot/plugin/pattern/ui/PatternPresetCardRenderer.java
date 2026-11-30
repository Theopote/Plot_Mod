package com.plot.plugin.pattern.ui;


import com.plot.ui.component.UIUtils;
import com.plot.plugin.pattern.model.PatternPreset;
import com.plot.plugin.ui.PluginSelectableCard;
import com.plot.utils.PlotI18n;
import imgui.ImDrawList;
import imgui.ImGui;

/** 图案预设卡片：缩略图 + 标签 + 选中高亮。 */
final class PatternPresetCardRenderer {
    /** 略宽以容纳中文预设名，列数仍由 {@link PatternPresetPanel} 自适应。 */
    static final float CARD_WIDTH = 112f;
    static final float CARD_HEIGHT = 118f;
    private static final float PREVIEW_HEIGHT = 80f;
    private static final float LABEL_PADDING = 4f;
    private PatternPresetCardRenderer() {
    }

    static boolean renderPresetCard(
            PatternPreset preset,
            PatternPreviewBuckets buckets,
            boolean selected) {
        if (preset == null) {
            return false;
        }

        String buttonId = "##pattern_preset_card_" + preset.getId().replace('/', '_');
        PluginSelectableCard.Frame frame = PluginSelectableCard.begin(
            buttonId, CARD_WIDTH, CARD_HEIGHT, 4f, selected);
        ImDrawList drawList = ImGui.getWindowDrawList();
        float previewY1 = frame.y0() + PREVIEW_HEIGHT;
        PatternPreviewRasterDraw.drawBuckets(
            drawList,
            buckets,
            frame.x0() + 2f,
            frame.y0() + 2f,
            frame.x1() - 2f,
            previewY1 - 2f,
            "plugin.pattern.preset_preview_empty");

        float labelY = previewY1 + LABEL_PADDING;
        PluginSelectableCard.drawCenteredLabel(
            drawList,
            preset.getDisplayName(),
            frame.x0(),
            labelY,
            CARD_WIDTH,
            frame.labelColor(),
            LABEL_PADDING);

        if (frame.hovered()) {
            String description = preset.getDisplayDescription();
            if (description != null && !description.isBlank()) {
                UIUtils.setTooltip(description);
            } else {
                UIUtils.setTooltip(preset.getDisplayName());
            }
        }
        return frame.clicked();
    }
}
