package com.plot.plugin.bridge;

import imgui.ImGui;
import imgui.flag.ImGuiCol;

/**
 * 桥梁面板 ImGui 文本辅助：按当前内容区宽度换行，并用 {@code textUnformatted}
 * 避免已格式化文案中的 {@code %} 走 printf。
 */
public final class BridgeUi {
    private BridgeUi() {
    }

    public static float wrapPos() {
        return ImGui.getCursorPosX() + Math.max(8f, ImGui.getContentRegionAvailX());
    }

    public static void wrap(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        float avail = ImGui.getContentRegionAvailX();
        if (avail < 8f) {
            ImGui.textUnformatted(text);
            return;
        }
        ImGui.pushTextWrapPos(ImGui.getCursorPosX() + avail);
        try {
            ImGui.textUnformatted(text);
        } finally {
            ImGui.popTextWrapPos();
        }
    }

    public static void wrapColored(int color, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        ImGui.pushStyleColor(ImGuiCol.Text, color);
        try {
            wrap(text);
        } finally {
            ImGui.popStyleColor();
        }
    }

    /** 单行安全带色文本（不换行、不走 printf，适合 sameLine 场景）。 */
    public static void inlineColored(int color, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        ImGui.pushStyleColor(ImGuiCol.Text, color);
        try {
            ImGui.textUnformatted(text);
        } finally {
            ImGui.popStyleColor();
        }
    }

    /** 标签置顶 + 全宽下拉框，避免窄侧栏中右侧标签被挤出裁切。 */
    public static boolean labeledBeginCombo(String label, String hiddenId, String previewValue) {
        if (label != null && !label.isEmpty()) {
            ImGui.textUnformatted(label);
        }
        ImGui.setNextItemWidth(Math.max(1f, ImGui.getContentRegionAvailX()));
        return ImGui.beginCombo("##" + hiddenId, previewValue);
    }
}
