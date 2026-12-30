package com.plot.plugin.road.ui;

import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.ui.editor.RoadFloatingEditorHost;
import com.plot.plugin.road.ui.editor.RoadFloatingEditorKind;
import com.plot.plugin.ui.PluginSectionCard;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;

/** 编辑 Tab 主工作区：概览、快速设计、专业工具启动器。 */
final class RoadEditWorkspace {
    private final RoadUiContext ctx;
    private final RoadDefaultParamsPanel defaultParamsPanel;
    private final RoadFloatingEditorHost floatingEditorHost;

    RoadEditWorkspace(
            RoadUiContext ctx,
            RoadDefaultParamsPanel defaultParamsPanel,
            RoadFloatingEditorHost floatingEditorHost) {
        this.ctx = ctx;
        this.defaultParamsPanel = defaultParamsPanel;
        this.floatingEditorHost = floatingEditorHost;
    }

    void renderSingle(RoadNetwork network, Road road) {
        int issueCount = RoadEditDiagnosticsBanner.countIssues(ctx, network, road);
        RoadEditOverviewStrip.render(ctx, network, road, issueCount);
        RoadEditDiagnosticsBanner.render(
            ctx,
            network,
            road,
            () -> floatingEditorHost.openOrFocus(ctx, RoadFloatingEditorKind.DIAGNOSTICS, road.getId()),
            issueCount);

        RoadCrossSectionPreviewSection.render(ctx);
        ImGui.spacing();
        RoadPresetCards.renderForRoadCompact(ctx, road, ctx::pushRoadEditHistory);
        ImGui.spacing();

        defaultParamsPanel.renderQuickTuneCard(
            () -> RoadRouteQuickTune.renderForRoad(ctx, road, ctx::pushRoadEditHistory));
        ImGui.spacing();

        RoadEditToolLauncher.renderSingle(ctx, floatingEditorHost, road.getId());
    }

    void renderMulti() {
        var selectedRoadIds = ctx.networkManager().getSelectedRoadIds();
        RoadBatchEditBanner.render(selectedRoadIds.size());

        RoadCrossSectionPreviewSection.render(ctx);
        ImGui.spacing();
        RoadPresetCards.renderForRoadsCompact(ctx, selectedRoadIds, ctx::pushRoadEditHistory);
        ImGui.spacing();

        RoadBatchQuickTune.render(ctx, selectedRoadIds, ctx::pushRoadEditHistory);
        ImGui.spacing();

        RoadEditToolLauncher.renderMulti(ctx, floatingEditorHost, selectedRoadIds);
    }

    /**
     * 未选中道路或空路网：不展示单路编辑面，仅保留选择入口与「新道路默认设置」。
     */
    void renderNoSelectionDefaults() {
        RoadNetwork network = ctx.networkManager().getNetwork();
        boolean emptyNetwork = network.getEdges().isEmpty();
        RoadUiWidgets.textWrappedColored(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr(emptyNetwork
                ? "plugin.road.style.no_roads_hint"
                : "plugin.road.edit.no_selection_hint"));
        ImGui.spacing();
        if (!RoadEditOverviewStrip.listEditableRoads(network).isEmpty()) {
            RoadEditOverviewStrip.renderRoadSelectorCombo(ctx, network, null);
            ImGui.spacing();
        }
        PluginSectionCard.render(
            "##road_edit_new_defaults",
            PlotI18n.tr("plugin.road.route.new_road_defaults"),
            null,
            PluginSectionCard.SectionTone.NEUTRAL,
            emptyNetwork,
            () -> {
                RoadCrossSectionPreviewSection.render(ctx);
                ImGui.spacing();
                RoadPresetCards.renderConfigCompact(ctx);
                defaultParamsPanel.renderQuickTuneCard(
                    () -> RoadRouteQuickTune.renderConfigDefaults(ctx));
                ImGui.spacing();
                PluginSectionCard.render(
                    "##road_edit_advanced_defaults",
                    PlotI18n.tr("plugin.road.route.advanced_defaults"),
                    null,
                    PluginSectionCard.SectionTone.NEUTRAL,
                    false,
                    defaultParamsPanel::renderAdvancedDefaultsCollapsible);
                // 桥梁结构 / 隧道默认已在「默认参数」内渲染，避免重复。
            });
    }
}
