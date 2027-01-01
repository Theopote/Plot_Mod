package com.plot.plugin.earthwork.ui;

import com.plot.plugin.earthwork.model.EarthworkWorkMode;
import com.plot.plugin.ui.PluginJobProgressUi;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImInt;


/** 土方插件顶部工具栏与落地进度控制。 */
public final class EarthworkToolbarPanel {
    private final EarthworkUiContext ctx;

    public EarthworkToolbarPanel(EarthworkUiContext ctx) {
        this.ctx = ctx;
    }

    public void render() {
        renderToolbar();
        renderActivePlacementControls();
    }

    private void renderToolbar() {
        float buttonWidth = Math.max(1f, (ImGui.getContentRegionAvailX() - ImGui.getStyle().getItemSpacingX()) / 2.0f);

        boolean undoDisabled = !ctx.projectHistory().canUndo();
        if (undoDisabled) {
            ImGui.beginDisabled();
        }
        if (ImGui.button(PlotI18n.tr("plugin.earthwork.undo"), buttonWidth, 0)) {
            ctx.setProject(ctx.projectHistory().undo(ctx.project()));
            EarthworkUiWidgets.syncSelectedRegionAfterHistory(ctx);
            ctx.clearPreview();
        }
        if (undoDisabled) {
            ImGui.endDisabled();
        }

        ImGui.sameLine();
        boolean redoDisabled = !ctx.projectHistory().canRedo();
        if (redoDisabled) {
            ImGui.beginDisabled();
        }
        if (ImGui.button(PlotI18n.tr("plugin.earthwork.redo"), buttonWidth, 0)) {
            ctx.setProject(ctx.projectHistory().redo(ctx.project()));
            EarthworkUiWidgets.syncSelectedRegionAfterHistory(ctx);
            ctx.clearPreview();
        }
        if (redoDisabled) {
            ImGui.endDisabled();
        }

        if (ctx.host().commands().peekUndoCommand() instanceof com.plot.core.command.commands.EarthworkGenerateCommand) {
            ImGui.textDisabled(PlotI18n.tr("plugin.earthwork.ui.undo_world_section"));
            ImGui.beginDisabled(ctx.host().placement().isBusy());
            if (ImGui.button(PlotI18n.tr("plugin.earthwork.ui.undo_world"), ImGui.getContentRegionAvailX(), 0)) {
                if (ctx.host().commands().undo()) {
                    ctx.terrainSnapshotCache().clear();
                    ctx.clearPreview();
                }
            }
            ImGui.endDisabled();
        }

        if (!ctx.projectStatus().isEmpty()) {
            EarthworkUiWidgets.textWrappedColored(
                EarthworkUiPresentation.statusColor(ctx.projectStatusLevel()), ctx.projectStatus());
        }
        ImGui.separator();
        renderWorkMode();
    }

    private void renderWorkMode() {
        EarthworkWorkMode current = ctx.config().getWorkMode();
        EarthworkWorkMode[] modes = EarthworkWorkMode.values();
        float spacing = ImGui.getStyle().getItemSpacingX();
        float btnWidth = Math.max(1f, (ImGui.getContentRegionAvailX() - spacing * (modes.length - 1)) / modes.length);
        for (int i = 0; i < modes.length; i++) {
            EarthworkWorkMode mode = modes[i];
            boolean active = mode == current;
            if (active) {
                ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, com.plot.plugin.ui.PluginUiColors.ACCENT_BLUE);
            }
            if (ImGui.button(PlotI18n.tr(mode.i18nKey()) + "##ew_mode_" + mode.name(), btnWidth, 0) && !active) {
                // 工作模式只切换界面与操作路径；不写回项目内高级合成参数。
                // 快速平整计算时由管线传入 clamped 副本（不写 site）；切回建造仍用原设置。
                ctx.config().setWorkMode(mode);
                ctx.config().save();
                ctx.invalidatePreview();
            }
            if (active) {
                ImGui.popStyleColor();
            }
            if (i < modes.length - 1) {
                ImGui.sameLine();
            }
        }
    }

    private void renderActivePlacementControls() {
        PluginJobProgressUi.renderPlacementProgress(
            ctx.host().placement(),
            "plugin.earthwork.placement_progress",
            "plugin.earthwork.build_in_progress_hint",
            "plugin.earthwork.cancel_placement");
        if (ctx.host().placement().isBusy()) {
            ImGui.separator();
        }
    }
}
