package com.plot.plugin.powerline.ui;


import com.plot.ui.component.UIUtils;
import com.plot.core.command.Command;
import com.plot.core.command.CommandService;
import com.plot.plugin.powerline.placement.PowerLineWorldCommandSync;
import com.plot.plugin.powerline.placement.PowerLineWorldCommands;
import com.plot.plugin.ui.PluginJobProgressUi;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;

/** 电力线路插件顶部工具栏。 */
public final class PowerLineToolbarPanel {
    private final PowerLineUiContext ctx;

    public PowerLineToolbarPanel(PowerLineUiContext ctx) {
        this.ctx = ctx;
    }

    public void render() {
        renderProjectHistoryToolbar();
        renderWorldPlacementToolbar();
        renderActivePlacementControls();

        if (!ctx.projectStatus().isEmpty()) {
            PowerLineUiWidgets.textColored(ctx.projectStatusSeverity().color(), ctx.projectStatus());
        }
        if (ctx.project().getLineCount() > 0) {
            ImGui.textUnformatted(PlotI18n.tr("plugin.powerline.route.current_line"));
            ImGui.sameLine();
            float width = ImGui.getContentRegionAvailX();
            if (width > 0f) {
                ImGui.setNextItemWidth(width);
            }
            PowerLineUiWidgets.renderLineSelector(ctx, false);
        }
        ImGui.separator();
    }

    private void renderProjectHistoryToolbar() {
        float buttonWidth = Math.max(1f,
            (ImGui.getContentRegionAvailX() - ImGui.getStyle().getItemSpacingX()) / 2.0f);

        boolean undoDisabled = !ctx.projectHistory().canUndo();
        if (undoDisabled) {
            ImGui.beginDisabled();
        }
        if (ImGui.button(PlotI18n.tr("plugin.powerline.undo") + "##powerline_project_undo", buttonWidth, 0)) {
            ctx.restoreWorkspaceSnapshot(ctx.projectHistory().undo(ctx.project(), ctx.designProject()));
            ctx.selection().retainExisting(ctx.project());
            ctx.setLineNameEditingId("");
        }
        if (ImGui.isItemHovered()) {
            UIUtils.setTooltip(PlotI18n.tr("hint.plot.powerline.undo_project"));
        }
        if (undoDisabled) {
            ImGui.endDisabled();
        }

        ImGui.sameLine();
        boolean redoDisabled = !ctx.projectHistory().canRedo();
        if (redoDisabled) {
            ImGui.beginDisabled();
        }
        if (ImGui.button(PlotI18n.tr("plugin.powerline.redo") + "##powerline_project_redo", buttonWidth, 0)) {
            ctx.restoreWorkspaceSnapshot(ctx.projectHistory().redo(ctx.project(), ctx.designProject()));
            ctx.selection().retainExisting(ctx.project());
            ctx.setLineNameEditingId("");
        }
        if (ImGui.isItemHovered()) {
            UIUtils.setTooltip(PlotI18n.tr("hint.plot.powerline.redo_project"));
        }
        if (redoDisabled) {
            ImGui.endDisabled();
        }
    }

    private void renderWorldPlacementToolbar() {
        CommandService commands = ctx.host().commands();
        Command undoCommand = commands.peekUndoCommand();
        Command redoCommand = peekRedoCommand(commands);

        if (!PowerLineWorldCommands.isPowerLineWorldCommand(undoCommand)
                && !PowerLineWorldCommands.isPowerLineWorldCommand(redoCommand)) {
            return;
        }

        // 标题单独一行；撤销/重做建造等宽占满下一行
        PowerLineUiWidgets.textColored(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr("plugin.powerline.undo_world_section"));

        float buttonWidth = Math.max(1f,
            (ImGui.getContentRegionAvailX() - ImGui.getStyle().getItemSpacingX()) / 2.0f);

        boolean undoWorldDisabled = !PowerLineWorldCommands.isPowerLineWorldCommand(undoCommand);
        if (undoWorldDisabled) {
            ImGui.beginDisabled();
        }
        if (ImGui.button(PlotI18n.tr("plugin.powerline.undo_world") + "##powerline_world_undo", buttonWidth, 0)) {
            if (commands.undo()) {
                PowerLineWorldCommandSync.afterUndo(undoCommand, ctx.state());
                ctx.invalidatePreview();
            }
        }
        if (ImGui.isItemHovered()) {
            UIUtils.setTooltip(PlotI18n.tr("hint.plot.powerline.undo_world"));
        }
        if (undoWorldDisabled) {
            ImGui.endDisabled();
        }

        ImGui.sameLine();
        boolean redoWorldDisabled = !PowerLineWorldCommands.isPowerLineWorldCommand(redoCommand);
        if (redoWorldDisabled) {
            ImGui.beginDisabled();
        }
        if (ImGui.button(PlotI18n.tr("plugin.powerline.redo_world") + "##powerline_world_redo", buttonWidth, 0)) {
            if (commands.redo()) {
                PowerLineWorldCommandSync.afterRedo(redoCommand, ctx.state());
                ctx.invalidatePreview();
            }
        }
        if (ImGui.isItemHovered()) {
            UIUtils.setTooltip(PlotI18n.tr("hint.plot.powerline.redo_world"));
        }
        if (redoWorldDisabled) {
            ImGui.endDisabled();
        }
    }

    private void renderActivePlacementControls() {
        PluginJobProgressUi.renderPlacementProgress(
            ctx.host().placement(),
            "plugin.powerline.placement_progress",
            "plugin.powerline.build_in_progress_wait",
            "plugin.powerline.cancel_placement");
    }

    private static Command peekRedoCommand(CommandService commands) {
        if (commands == null || !commands.canRedo()) {
            return null;
        }
        int nextIndex = commands.getCurrentIndex() + 1;
        if (nextIndex < 0 || nextIndex >= commands.size()) {
            return null;
        }
        return commands.history().get(nextIndex);
    }
}
