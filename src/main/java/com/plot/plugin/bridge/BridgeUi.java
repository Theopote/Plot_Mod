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
}
