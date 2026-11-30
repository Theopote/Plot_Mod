package com.plot.plugin.powerline.ui;


import com.plot.ui.component.UIUtils;
import com.plot.plugin.powerline.model.PowerLineFootprint;
import com.plot.plugin.powerline.style.PowerLineSpacingPolicy;
import com.plot.plugin.ui.PluginSelectableCard;
import imgui.ImColor;
import imgui.ImDrawList;
import imgui.ImGui;

/** 杆塔间距密度预设卡片（杆塔分布缩略图 + 标签）。 */
public final class PowerLineSpacingCardRenderer {
    public static final float CARD_WIDTH = 80f;
    public static final float CARD_HEIGHT = 64f;
    private static final float PREVIEW_HEIGHT = 36f;
    private static final float LABEL_PADDING = 3f;

    private static final int COLOR_PATH = ImColor.rgba(0x60, 0x7D, 0x8B, 0xFF);
    private static final int COLOR_POLE = ImColor.rgba(0xE0, 0xE0, 0xE0, 0xFF);

    private PowerLineSpacingCardRenderer() {
    }

    public static boolean renderSpacingCard(
            PowerLineFootprint line,
            PowerLineUiPresets.SpacingDensity density,
            String label,
            boolean selected) {
        String buttonId = "##powerline_spacing_card_" + density.name();
        PluginSelectableCard.Frame frame = PluginSelectableCard.begin(
            buttonId, CARD_WIDTH, CARD_HEIGHT, 3f, selected);
        ImDrawList drawList = ImGui.getWindowDrawList();
        float previewBottom = frame.y0() + PREVIEW_HEIGHT;
        drawSpacingPreview(
            drawList,
            line,
            density,
            frame.x0() + 6f,
            frame.y0() + 6f,
            frame.x1() - 6f,
            previewBottom - 4f);

        float labelY = previewBottom + LABEL_PADDING;
        PluginSelectableCard.drawCenteredLabel(
            drawList, label, frame.x0(), labelY, CARD_WIDTH, frame.labelColor(), LABEL_PADDING);

        if (frame.hovered()) {
            UIUtils.setTooltip(label);
        }
        return frame.clicked();
    }

    static void drawSpacingPreview(
            ImDrawList drawList,
            PowerLineFootprint line,
            PowerLineUiPresets.SpacingDensity density,
            float x0,
            float y0,
            float x1,
            float y1) {
        float midY = (y0 + y1) * 0.5f;
        drawList.addLine(x0, midY, x1, midY, COLOR_PATH, 1.5f);

        int poleCount = poleCountFor(line, density);
        for (int i = 0; i < poleCount; i++) {
            float t = poleCount == 1 ? 0.5f : (float) i / (poleCount - 1);
            float x = x0 + (x1 - x0) * t;
            drawList.addLine(x, midY - 8f, x, midY + 2f, COLOR_POLE, 2f);
            drawList.addCircleFilled(x, midY - 8f, 2f, COLOR_POLE);
        }
    }

    static int poleCountFor(PowerLineFootprint line, PowerLineUiPresets.SpacingDensity density) {
        double span = PowerLineSpacingPolicy.profileFor(line).maxSpacingFor(density);
        if (span <= 0.0) {
            return 4;
        }
        int poles = (int) Math.round(200.0 / span) + 1;
        return Math.max(3, Math.min(8, poles));
    }

}
