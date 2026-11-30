package com.plot.plugin.powerline.ui;


import com.plot.ui.component.UIUtils;
import com.plot.plugin.powerline.PowerLineSagUtils;
import com.plot.plugin.ui.PluginSelectableCard;
import imgui.ImColor;
import imgui.ImDrawList;
import imgui.ImGui;

import java.util.List;

/** 导线垂度预设卡片（曲线缩略图 + 标签）。 */
public final class PowerLineSagCardRenderer {
    public static final float CARD_WIDTH = 80f;
    public static final float CARD_HEIGHT = 64f;
    private static final float PREVIEW_HEIGHT = 36f;
    private static final float LABEL_PADDING = 3f;

    private static final int COLOR_POLE = ImColor.rgba(0x8D, 0x6E, 0x63, 0xFF);
    private static final int COLOR_WIRE = ImColor.rgba(0x9E, 0x9E, 0x9E, 0xFF);

    private PowerLineSagCardRenderer() {
    }

    public static boolean renderSagCard(
            PowerLineUiPresets.WireSag sag,
            String label,
            boolean selected) {
        String buttonId = "##powerline_sag_card_" + sag.name();
        PluginSelectableCard.Frame frame = PluginSelectableCard.begin(
            buttonId, CARD_WIDTH, CARD_HEIGHT, 3f, selected);
        ImDrawList drawList = ImGui.getWindowDrawList();
        float previewBottom = frame.y0() + PREVIEW_HEIGHT;
        drawSagPreview(
            drawList,
            sag.ratio(),
            PowerLineSagUtils.DEFAULT_MAX_SAG_DEPTH,
            frame.x0() + 4f,
            frame.y0() + 4f,
            frame.x1() - 4f,
            previewBottom - 2f);

        float labelY = previewBottom + LABEL_PADDING;
        PluginSelectableCard.drawCenteredLabel(
            drawList, label, frame.x0(), labelY, CARD_WIDTH, frame.labelColor(), LABEL_PADDING);

        if (frame.hovered()) {
            UIUtils.setTooltip(label);
        }
        return frame.clicked();
    }

    static void drawSagPreview(
            ImDrawList drawList,
            double sagRatio,
            double maxSagDepthBlocks,
            float x0,
            float y0,
            float x1,
            float y1) {
        float poleTopY = y0 + 4f;
        float poleBottomY = y1 - 2f;
        float leftX = x0 + (x1 - x0) * 0.18f;
        float rightX = x1 - (x1 - x0) * 0.18f;
        float spanLength = 20.0f;

        drawList.addLine(leftX, poleTopY, leftX, poleBottomY, COLOR_POLE, 2f);
        drawList.addLine(rightX, poleTopY, rightX, poleBottomY, COLOR_POLE, 2f);

        List<Double> profile = PowerLineSagUtils.computeSagProfile(
            spanLength,
            0.0,
            0.0,
            sagRatio,
            12,
            maxSagDepthBlocks);
        float wireTopY = poleTopY + 2f;
        float maxSagDepth = (float) profile.stream().mapToDouble(v -> -v).max().orElse(0.0);
        if (maxSagDepth < 0.001f) {
            maxSagDepth = (float) (spanLength * sagRatio);
        }
        float sagScale = maxSagDepth > 0.001
            ? Math.min(10f, (poleBottomY - wireTopY - 4f) / maxSagDepth)
            : 1f;

        float prevX = leftX;
        float prevY = wireTopY;
        for (int i = 0; i < profile.size(); i++) {
            double t = (double) i / (profile.size() - 1);
            float x = leftX + (rightX - leftX) * (float) t;
            float sagDrop = (float) (-profile.get(i)) * sagScale;
            float y = wireTopY + sagDrop;
            if (i > 0) {
                drawList.addLine(prevX, prevY, x, y, COLOR_WIRE, 1.8f);
            }
            prevX = x;
            prevY = y;
        }
    }

}
