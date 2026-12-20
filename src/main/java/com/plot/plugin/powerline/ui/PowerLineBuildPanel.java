package com.plot.plugin.powerline.ui;

import com.plot.plugin.powerline.PowerLineGenerationResult;
import com.plot.plugin.powerline.PowerLineOverrideUtils;
import com.plot.plugin.powerline.model.PoleOverride;
import com.plot.plugin.powerline.model.TowerRole;
import com.plot.plugin.powerline.preview.overlay.PowerLineCanvasPreviewOverlay;
import com.plot.plugin.powerline.preview.overlay.TowerPreviewMarker;
import com.plot.plugin.powerline.style.PowerLineStyleEditor;
import com.plot.plugin.powerline.style.PowerLineStylePreset;
import com.plot.plugin.powerline.model.PowerLineFootprint;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;

/** 建造 Tab：预览摘要、生成预览、落地。 */
public final class PowerLineBuildPanel {
    private final PowerLineUiContext ctx;
    private final PowerLineBuildActions buildActions;

    public PowerLineBuildPanel(PowerLineUiContext ctx) {
        this.ctx = ctx;
        this.buildActions = new PowerLineBuildActions(ctx);
    }

    public void render() {
        ctx.selection().retainExisting(ctx.project());
        PowerLineFootprint line = ctx.selection().primary(ctx.project());
        renderCurrentLineHeader();
        if (line == null) {
            PowerLineUiWidgets.textColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.powerline.select_line_hint"));
            return;
        }
        if (ctx.isMultiLineSelection()) {
            renderMultiLineBatchBuild();
            return;
        }
        renderPreviewSection(line);
        ImGui.separator();
        buildActions.renderBuildAction(line);
    }

    private void renderMultiLineBatchBuild() {
        java.util.List<PowerLineFootprint> targets = ctx.selection().resolve(ctx.project());
        int totalPoles = 0;
        double totalLength = 0.0;
        for (PowerLineFootprint target : targets) {
            totalPoles += target.estimatePoleCount(ctx.coordinates());
            totalLength += target.computeWorldPathLength(ctx.coordinates());
        }
        ImGui.separator();
        PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.batch.header", targets.size()));
        PowerLineUiWidgets.textColored(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr("plugin.powerline.batch.build_summary", targets.size(), totalPoles, formatBlocks(totalLength)));

        com.plot.api.world.PlacementReadiness readiness =
            ctx.host().projection().checkWorldModificationReadiness();
        if (!readiness.ready()) {
            PowerLineUiWidgets.textColored(PluginUiColors.ERROR_SOFT, readiness.message());
        }
        ImGui.spacing();
        boolean disabled = !readiness.ready() || ctx.host().placement().isBusy();
        if (disabled) {
            ImGui.beginDisabled();
        }
        if (ImGui.button(
                PlotI18n.tr("plugin.powerline.batch.build_all", targets.size()) + "##batch_build_all",
                ImGui.getContentRegionAvailX(),
                0)) {
            ctx.actions().buildSelectedLinesInWorld();
        }
        if (disabled) {
            ImGui.endDisabled();
        }
    }

    private void renderPreviewSection(PowerLineFootprint line) {
        ImGui.separator();
        PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.build.preview_section"));
        renderPreviewSummary(line);
        ImGui.spacing();
        buildActions.renderPreviewActions(line);
    }

    private void renderCurrentLineHeader() {
        PowerLineUiWidgets.text(PlotI18n.tr("plugin.powerline.route.current_line"));
        ImGui.sameLine();
        float width = ImGui.getContentRegionAvail().x;
        if (width > 0f) {
            ImGui.setNextItemWidth(width);
        }
        PowerLineUiWidgets.renderLineSelector(ctx, false);
    }

    private void renderPreviewSummary(PowerLineFootprint line) {
        ctx.syncPreviewValidity(line);
        PowerLineGenerationResult result = ctx.hasValidPreview(line) ? ctx.lastGenerationResult() : null;

        if (result == null) {
            double worldLength = line.computeWorldPathLength(ctx.coordinates());
            int poleEstimate = line.estimatePoleCount(ctx.coordinates());
            PowerLineUiWidgets.textColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr(
                    "plugin.powerline.build.compact_summary_estimate",
                    poleEstimate,
                    formatBlocks(worldLength)));
            PowerLineUiWidgets.textColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.powerline.build.no_preview"));
            return;
        }

        double worldLength = line.computeWorldPathLength(ctx.coordinates());
        PowerLineUiWidgets.text(PlotI18n.tr(
            "plugin.powerline.build.compact_summary",
            result.poleCount,
            formatBlocks(worldLength),
            formatBlockCount(result.blockCount())));
        renderInspectionSummary(line);
        renderStyleLine(line);
    }

    private void renderInspectionSummary(PowerLineFootprint line) {
        PowerLineCanvasPreviewOverlay overlay = ctx.state().getCanvasPreviewOverlay();
        if (overlay == null || !line.getId().equals(overlay.lineId())) {
            return;
        }
        PowerLineCanvasPreviewOverlay.PreviewStats stats = overlay.stats();
        PowerLineUiWidgets.textColored(
            PluginUiColors.STATUS_OK,
            PlotI18n.tr(
                "plugin.powerline.build.preview_inspection",
                stats.towerCount(),
                stats.spanCount(),
                stats.angleTowerCount(),
                stats.terrainInsertCount()));
        if (stats.userOverrideCount() > 0) {
            PowerLineUiWidgets.textColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr(
                    "plugin.powerline.build.preview_user_overrides",
                    stats.userOverrideCount()));
        }
        String selectedSiteId = ctx.state().getSelectedCanvasPoleSiteId();
        if (selectedSiteId != null && !selectedSiteId.isBlank()) {
            overlay.markers().stream()
                .filter(marker -> selectedSiteId.equals(marker.poleSiteId()))
                .findFirst()
                .ifPresent(marker -> renderSelectedTowerQuickActions(line, marker));
        }
    }

    private void renderSelectedTowerQuickActions(PowerLineFootprint line, TowerPreviewMarker marker) {
        PowerLineUiWidgets.textColored(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr(
                "plugin.powerline.build.preview_selected_tower",
                PowerLineUiFormat.format(marker.stationing()),
                marker.designLabel() != null && !marker.designLabel().isBlank()
                    ? marker.designLabel()
                    : PlotI18n.tr("plugin.powerline.canvas_preview.design_unknown")));

        TowerRole[] roles = {
            TowerRole.SUSPENSION,
            TowerRole.ANGLE,
            TowerRole.DEAD_END,
            TowerRole.TERMINAL
        };
        PoleOverride existing = PowerLineOverrideUtils.findOverride(line, marker.stationing());
        TowerRole currentOverride = existing != null ? existing.getRoleOverride() : null;
        String currentLabel = currentOverride == null
            ? PlotI18n.tr("plugin.powerline.build.selected_tower_role_auto")
            : localizedRoleName(currentOverride);

        ImGui.setNextItemWidth(Math.max(120f, ImGui.getContentRegionAvailX() * 0.55f));
        if (ImGui.beginCombo(
                PlotI18n.tr("plugin.powerline.build.selected_tower_role") + "##sel_tower_role",
                currentLabel)) {
            if (ImGui.selectable(
                    PlotI18n.tr("plugin.powerline.build.selected_tower_role_auto") + "##role_auto",
                    currentOverride == null)) {
                ctx.pushEditSnapshot();
                PowerLineOverrideUtils.setRoleOverride(line, marker.stationing(), null);
                ctx.calculatePreview(line, true);
            }
            for (TowerRole role : roles) {
                if (ImGui.selectable(localizedRoleName(role) + "##role_" + role.name(), currentOverride == role)) {
                    ctx.pushEditSnapshot();
                    PowerLineOverrideUtils.setRoleOverride(line, marker.stationing(), role);
                    ctx.calculatePreview(line, true);
                }
            }
            ImGui.endCombo();
        }
    }

    private static String localizedRoleName(TowerRole role) {
        return switch (role) {
            case SUSPENSION -> PlotI18n.tr("plugin.powerline.pole_role_suspension");
            case ANGLE -> PlotI18n.tr("plugin.powerline.pole_role_angle");
            case DEAD_END -> PlotI18n.tr("plugin.powerline.pole_role_dead_end");
            case TERMINAL -> PlotI18n.tr("plugin.powerline.pole_role_terminal");
            case SPECIAL -> PlotI18n.tr("plugin.powerline.pole_role_special");
        };
    }

    private void renderStyleLine(PowerLineFootprint line) {
        PowerLineStylePreset basePreset = PowerLineStyleEditor.resolveBasePreset(
            line,
            ctx.state().getDesignProject());
        if (basePreset != null) {
            String styleLabel = com.plot.plugin.powerline.style.UserPoleDesignTemplateCatalog.displayLabel(
                basePreset);
            if (PowerLineStyleEditor.isModified(line)) {
                styleLabel += PowerLineUiTextGlyphSafety.INLINE_SEPARATOR
                    + PlotI18n.tr("plugin.powerline.style.modified_badge");
            }
            PowerLineUiWidgets.textColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.powerline.build.style_preset", styleLabel));
            return;
        }
        PowerLineUiWidgets.textColored(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr("plugin.powerline.build.style_custom"));
    }

    private static String formatBlocks(double blocks) {
        return PowerLineUiFormat.format(blocks);
    }

    private static String formatBlockCount(int blocks) {
        return String.format(java.util.Locale.ROOT, "%,d", blocks);
    }

    public void renderBuildConfirmPopup() {
        buildActions.renderBuildConfirmPopup();
    }
}
