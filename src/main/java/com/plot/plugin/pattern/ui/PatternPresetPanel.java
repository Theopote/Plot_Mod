package com.plot.plugin.pattern.ui;

import com.plot.plugin.pattern.model.PatternFootprint;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImString;

/** 图案预设保存弹窗（列表浏览已统一由 {@link PatternPresetBrowserPanel} 承担）。 */
public final class PatternPresetPanel {
    private final PatternUiContext ctx;
    private final ImString newPresetName = new ImString(64);
    private boolean savePresetPopupPending = false;

    public PatternPresetPanel(PatternUiContext ctx) {
        this.ctx = ctx;
    }

    public void openSavePresetPopup() {
        savePresetPopupPending = true;
    }

    public void renderSavePresetPopup() {
        boolean justOpened = false;
        if (savePresetPopupPending) {
            ImGui.openPopup("##pattern_save_preset");
            savePresetPopupPending = false;
            justOpened = true;
        }

        if (ImGui.beginPopupModal("##pattern_save_preset", ImGuiWindowFlags.AlwaysAutoResize)) {
            ImGui.textUnformatted(PlotI18n.tr("plugin.pattern.preset_name_label"));
            ImGui.setNextItemWidth(240f);
            if (justOpened) {
                ImGui.setKeyboardFocusHere();
            }
            boolean enterPressed = ImGui.inputText(
                "##pattern_new_preset_name",
                newPresetName,
                imgui.flag.ImGuiInputTextFlags.EnterReturnsTrue);

            ImGui.spacing();
            if (enterPressed || ImGui.button(PlotI18n.tr("plugin.pattern.preset_save"), 96, 0)) {
                if (saveCurrentAsPreset()) {
                    ImGui.closeCurrentPopup();
                }
            }
            ImGui.sameLine();
            if (ImGui.button(PlotI18n.tr("button.plot.cancel"), 96, 0)) {
                newPresetName.set("");
                ImGui.closeCurrentPopup();
            }
            ImGui.endPopup();
        }
    }

    private boolean saveCurrentAsPreset() {
        String name = com.plot.ui.utils.ImStringUtf8.read(newPresetName).trim();
        if (name.isEmpty()) {
            ctx.setProjectStatus(PlotI18n.tr("plugin.pattern.preset_name_empty"));
            return false;
        }

        PatternFootprint footprint = ctx.selection().primary(ctx.project());
        if (footprint == null) {
            ctx.setProjectStatus(PlotI18n.tr("plugin.pattern.no_footprint_selected"));
            return false;
        }

        ctx.actions().saveAsPreset(footprint, name);
        newPresetName.set("");
        return true;
    }

    public void resetSelection() {
        // 保留空方法以兼容来源切换回调。
    }
}
