package com.plot.plugin.bridge;

import imgui.ImGui;
import imgui.flag.ImGuiCond;

/** Shared placement for bridge floating editors / browsers. */
final class BridgePopupWindows {
    private BridgePopupWindows() {
    }

    /** Center the next window when it first appears this open cycle. */
    static void centerAppearing() {
        float cx = ImGui.getIO().getDisplaySizeX() * 0.5f;
        float cy = ImGui.getIO().getDisplaySizeY() * 0.5f;
        ImGui.setNextWindowPos(cx, cy, ImGuiCond.Appearing, 0.5f, 0.5f);
    }
}
