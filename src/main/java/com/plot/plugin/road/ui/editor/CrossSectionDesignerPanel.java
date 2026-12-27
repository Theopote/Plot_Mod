package com.plot.plugin.road.ui.editor;

import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadCrossSectionPreviewRenderer;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.section.CrossSectionDraft;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.pipeline.crosssection.ResolvedBridgeStructure;
import com.plot.plugin.road.ui.BridgeStructureControls;
import com.plot.plugin.road.ui.CrossSectionDraftEditor;
import com.plot.plugin.road.ui.CrossSectionDraftEditorOptions;
import com.plot.plugin.road.ui.CrossSectionDraftMutator;
import com.plot.plugin.road.ui.RoadCrossSectionEditor;
import com.plot.plugin.road.ui.RoadUiContext;
import com.plot.plugin.ui.PluginSectionCard;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiTabBarFlags;
import imgui.flag.ImGuiTabItemFlags;
import imgui.flag.ImGuiWindowFlags;

/**
 * 横断面设计器双栏面板：右参（分页签）+ 左实时预览。
 * <p>
 * 供道路级 {@link CrossSectionDesignerWindow} 与变截面详情复用。
 */
public final class CrossSectionDesignerPanel {

    private static final float SECTION_PREVIEW_FRACTION = 0.60f;

    private RoadCrossSectionPreviewRenderer.CrossSectionLayout cachedPreviewLayout;
    private ResolvedCrossSection cachedResolvedSection;
    private ResolvedBridgeStructure cachedResolvedBridge;
    private long cachedPreviewFingerprint = Long.MIN_VALUE;
    private final CrossSectionSegmentPreview segmentPreview = new CrossSectionSegmentPreview();

    /**
     * @param beforeBridgeMutation 修改桥墩/护栏前的会话撤销检查点；可为 null
     */
    public void renderForRoad(
            RoadUiContext ctx,
            CrossSectionDraftMutator mutator,
            RoadNetwork network,
            Road road,
            RoadSystemConfig config,
            boolean includeBridge,
            Road bridgeRoad,
            Runnable beforeBridgeMutation) {
        if (mutator == null || road == null || config == null) {
            return;
        }
        renderDualColumn(
            ctx,
            mutator,
            includeBridge,
            bridgeRoad,
            beforeBridgeMutation,
            () -> renderRoadPreview(road, config));
    }

    /**
     * 桩号断面详情：右侧参数仍绑定 draft；若 {@code previewOverride} 非空则左侧预览用插值断面。
     */
    public void renderForDraft(
            RoadUiContext ctx,
            CrossSectionDraftMutator mutator,
            CrossSectionDraft draft,
            RoadSystemConfig config,
            ResolvedCrossSection previewOverride,
            float overrideMaxSlope) {
        renderForDraft(ctx, mutator, draft, config, previewOverride, overrideMaxSlope, null, 0f);
    }

    public void renderForDraft(
            RoadUiContext ctx,
            CrossSectionDraftMutator mutator,
            CrossSectionDraft draft,
            RoadSystemConfig config,
            ResolvedCrossSection previewOverride,
            float overrideMaxSlope,
            Runnable beforeMutation,
            float extraSiblingWidth) {
        if (mutator == null || draft == null || config == null) {
            return;
        }
        renderDualColumn(
            ctx,
            mutator,
            false,
            null,
            beforeMutation,
            extraSiblingWidth,
            () -> {
                if (previewOverride != null) {
                    float maxSlope = Float.isFinite(overrideMaxSlope) && overrideMaxSlope > 0f
                        ? overrideMaxSlope
                        : config.getMaxSlope();
                    renderResolvedPreview(previewOverride, maxSlope);
                } else {
                    renderDraftPreview(draft, config);
                }
            });
    }

    public void invalidate() {
        cachedPreviewLayout = null;
        cachedResolvedSection = null;
        cachedResolvedBridge = null;
        cachedPreviewFingerprint = Long.MIN_VALUE;
        segmentPreview.invalidate();
    }

    private void renderDualColumn(
            RoadUiContext ctx,
            CrossSectionDraftMutator mutator,
            boolean includeBridge,
            Road bridgeRoad,
            Runnable beforeBridgeMutation,
            Runnable previewRenderer) {
        renderDualColumn(ctx, mutator, includeBridge, bridgeRoad, beforeBridgeMutation, 0f, previewRenderer);
    }

    private void renderDualColumn(
            RoadUiContext ctx,
            CrossSectionDraftMutator mutator,
            boolean includeBridge,
            Road bridgeRoad,
            Runnable beforeBridgeMutation,
            float extraSiblingWidth,
            Runnable previewRenderer) {
        float totalWidth = ImGui.getContentRegionAvailX();
        float columnHeight = ImGui.getContentRegionAvailY();
        if (totalWidth < 80f || columnHeight < 40f) {
            return;
        }
        float spacing = ImGui.getStyle().getItemSpacingX();
        // 页签文案完整显示所需右栏宽；左右等宽 + 外部左轨宽 → 驱动外壳加宽。
        float tabsWidth = measureParamsTabsWidth(includeBridge);
        RoadFloatingEditorShell.noteContentMinWidth(tabsWidth * 2f + spacing + Math.max(0f, extraSiblingWidth));
        float columnWidth = Math.max(80f, (totalWidth - spacing) * 0.5f);
        float startX = ImGui.getCursorPosX();
        float startY = ImGui.getCursorPosY();

        // 先右侧参数再左侧预览，保证同帧看到改参效果。
        ImGui.setCursorPos(startX + columnWidth + spacing, startY);
        ImGui.beginChild(
            "##xs_params",
            columnWidth,
            columnHeight,
            true,
            ImGuiWindowFlags.NoScrollbar);
        try {
            renderQuickPresetCombo(ctx, mutator, bridgeRoad, beforeBridgeMutation);
            // 不 ResizeDown 挤压页签；宽度不够时由外壳加宽（触顶后再滚动）。
            if (ImGui.beginTabBar("##xs_tabs", ImGuiTabBarFlags.FittingPolicyScroll)) {
                try {
                    renderParamsTabs(ctx, mutator, includeBridge, bridgeRoad, beforeBridgeMutation);
                } finally {
                    ImGui.endTabBar();
                }
            }
        } finally {
            ImGui.endChild();
        }

        ImGui.setCursorPos(startX, startY);
        ImGui.pushStyleColor(ImGuiCol.ChildBg, PluginUiColors.PANEL_BG_DARK);
        try {
            ImGui.beginChild(
                "##xs_preview",
                columnWidth,
                columnHeight,
                true,
                ImGuiWindowFlags.NoScrollbar);
            try {
                previewRenderer.run();
            } finally {
                ImGui.endChild();
            }
        } finally {
            ImGui.popStyleColor();
        }
    }

    private static final String XS_SECTION = "plugin.road.floating_editor.cross_section.section.";

    private void renderParamsTabs(
            RoadUiContext ctx,
            CrossSectionDraftMutator mutator,
            boolean includeBridge,
            Road bridgeRoad,
            Runnable beforeBridgeMutation) {
        if (ImGui.beginTabItem(
            PlotI18n.tr("plugin.road.floating_editor.cross_section.tab.structure"),
            ImGuiTabItemFlags.None)) {
            try {
                beginParamsTabBody("structure");
                try {
                    var opts = CrossSectionDraftEditorOptions.styleFloatingStructure();
                    var furnitureOpts = CrossSectionDraftEditorOptions.styleBatch();
                    sectionCard("##xs_sec_carriageway", "carriageway", true, () ->
                        CrossSectionDraftEditor.renderCarriagewayCore(ctx, mutator, opts));
                    // 单车道无可分隔对象：分车道宽与标线卡一并隐藏（车道数改回 1 时 mutator 已清标线）。
                    if (mutator.draft() != null && mutator.draft().laneCount() > 1) {
                        sectionCard("##xs_sec_lane_widths", "lane_widths", false, () ->
                            CrossSectionDraftEditor.renderLaneWidths(ctx, mutator, opts));
                        sectionCard("##xs_sec_markings", "markings", true, () ->
                            CrossSectionDraftEditor.renderMarkings(ctx, mutator, opts));
                    }
                    // 原「附属设施」页：中央隔离带放在结构页底部（路灯改由专业路灯设计器设置）。
                    sectionCard("##xs_sec_median", "median", true, () ->
                        CrossSectionDraftEditor.renderMedian(ctx, mutator, furnitureOpts));
                } finally {
                    endParamsTabBody();
                }
            } finally {
                ImGui.endTabItem();
            }
        }
        if (ImGui.beginTabItem(
            PlotI18n.tr("plugin.road.floating_editor.cross_section.tab.sidewalks"),
            ImGuiTabItemFlags.None)) {
            try {
                beginParamsTabBody("sidewalks");
                try {
                    var opts = CrossSectionDraftEditorOptions.styleFloatingStrips();
                    sectionCard("##xs_sec_strips", "strips", true, () ->
                        CrossSectionDraftEditor.renderAppearanceStrips(ctx, mutator, opts));
                } finally {
                    endParamsTabBody();
                }
            } finally {
                ImGui.endTabItem();
            }
        }
        if (ImGui.beginTabItem(
            PlotI18n.tr("plugin.road.floating_editor.cross_section.tab.slope"),
            ImGuiTabItemFlags.None)) {
            try {
                beginParamsTabBody("slope");
                try {
                    var opts = CrossSectionDraftEditorOptions.styleFloatingSlope();
                    // 最大纵坡在纵断面工作区设置，横断面边坡页不再重复。
                    sectionCard("##xs_sec_edge", "edge", true, () ->
                        CrossSectionDraftEditor.renderRoadsideEdge(ctx, mutator, opts));
                    sectionCard("##xs_sec_batter", "batter", true, () ->
                        CrossSectionDraftEditor.renderSlopeRatios(ctx, mutator, opts));
                } finally {
                    endParamsTabBody();
                }
            } finally {
                ImGui.endTabItem();
            }
        }
        if (ImGui.beginTabItem(
            PlotI18n.tr("plugin.road.floating_editor.cross_section.tab.materials"),
            ImGuiTabItemFlags.None)) {
            try {
                beginParamsTabBody("materials");
                try {
                    var opts = CrossSectionDraftEditorOptions.styleBatch();
                    sectionCard("##xs_sec_pavement", "pavement", true, () ->
                        CrossSectionDraftEditor.renderPavementMaterials(ctx, mutator, opts));
                    if (mutator.draft() != null
                            && (mutator.draft().includeShoulder()
                            || mutator.draft().includeBikeLane()
                            || mutator.draft().includeMedian())) {
                        sectionCard("##xs_sec_strip_mats", "strip_mats", true, () ->
                            CrossSectionDraftEditor.renderStripMaterials(ctx, mutator, opts));
                    }
                    if (mutator.draft() != null
                            && mutator.draft().roadsideEdgeMode() != com.plot.plugin.road.model.section.RoadsideEdgeMode.NONE) {
                        sectionCard("##xs_sec_slope_mats", "slope_mats", true, () ->
                            CrossSectionDraftEditor.renderSlopeMaterials(ctx, mutator, opts));
                    }
                    if (mutator.draft() != null
                            && (mutator.draft().laneCount() > 1
                                || mutator.draft().centerLineStyle() == com.plot.plugin.road.model.section.CenterLineStyle.RAIL)) {
                        sectionCard("##xs_sec_marking_mat", "marking_mat", true, () ->
                            CrossSectionDraftEditor.renderMarkingMaterial(ctx, mutator, opts));
                    }
                } finally {
                    endParamsTabBody();
                }
            } finally {
                ImGui.endTabItem();
            }
        }
        if (includeBridge && bridgeRoad != null
                && ImGui.beginTabItem(
                    PlotI18n.tr("plugin.road.floating_editor.cross_section.tab.bridge"),
                    ImGuiTabItemFlags.None)) {
            try {
                beginParamsTabBody("bridge");
                try {
                    sectionCard("##xs_sec_piers", "piers", true, () ->
                        BridgeStructureControls.renderRoadOverridePiers(
                            ctx, bridgeRoad, beforeBridgeMutation));
                    sectionCard("##xs_sec_guardrail", "guardrail", true, () ->
                        BridgeStructureControls.renderRoadOverrideGuardrail(
                            ctx, bridgeRoad, beforeBridgeMutation));
                } finally {
                    endParamsTabBody();
                }
            } finally {
                ImGui.endTabItem();
            }
        }
    }

    private static void sectionCard(String id, String titleKey, boolean defaultOpen, Runnable body) {
        PluginSectionCard.render(
            id,
            PlotI18n.tr(XS_SECTION + titleKey),
            null,
            PluginSectionCard.SectionTone.NEUTRAL,
            defaultOpen,
            body);
    }

    private void renderRoadPreview(Road road, RoadSystemConfig config) {
        // 典型横断面设计器必须预览正在编辑的默认断面；若走中点变截面解析，
        // 指纹虽变但画面仍是桩号模板，看起来像「改了预览却不动」。
        long fingerprint = RoadCrossSectionEditor.previewFingerprint(road, config);
        if (cachedPreviewLayout == null || cachedResolvedSection == null || cachedPreviewFingerprint != fingerprint) {
            cachedPreviewLayout = RoadCrossSectionEditor.previewLayoutForTypicalRoad(road, config);
            cachedResolvedSection = RoadCrossSectionEditor.resolveTypicalPreviewCrossSection(road, config);
            cachedResolvedBridge = ResolvedBridgeStructure.resolve(road, config)
                .withCarriagewayWidth(cachedResolvedSection.carriagewayWidth);
            cachedPreviewFingerprint = fingerprint;
        }
        renderDimensionSummaryBar(cachedPreviewLayout);
        float availY = ImGui.getContentRegionAvailY();
        float gap = ImGui.getStyle().getItemSpacingY();
        float sectionH = Math.max(80f, (availY - gap) * SECTION_PREVIEW_FRACTION);
        float segmentH = Math.max(72f, availY - gap - sectionH);
        RoadCrossSectionEditor.renderPreviewWithLayout(cachedPreviewLayout, sectionH);
        segmentPreview.render(cachedResolvedSection, cachedResolvedBridge, fingerprint, segmentH);
    }

    private void renderDraftPreview(
            CrossSectionDraft draft,
            RoadSystemConfig config) {
        long fingerprint = RoadCrossSectionEditor.previewFingerprint(draft);
        if (cachedPreviewLayout == null || cachedResolvedSection == null || cachedPreviewFingerprint != fingerprint) {
            cachedPreviewLayout = RoadCrossSectionEditor.previewLayoutForDraft(draft, config);
            cachedResolvedSection = ResolvedCrossSection.resolve(draft.toCrossSection(), config);
            cachedResolvedBridge = null;
            cachedPreviewFingerprint = fingerprint;
        }
        renderDimensionSummaryBar(cachedPreviewLayout);
        float availY = ImGui.getContentRegionAvailY();
        float gap = ImGui.getStyle().getItemSpacingY();
        float sectionH = Math.max(80f, (availY - gap) * SECTION_PREVIEW_FRACTION);
        float segmentH = Math.max(72f, availY - gap - sectionH);
        RoadCrossSectionEditor.renderPreviewWithLayout(cachedPreviewLayout, sectionH);
        segmentPreview.render(cachedResolvedSection, fingerprint, segmentH);
    }

    private void renderResolvedPreview(ResolvedCrossSection resolved, float maxSlope) {
        long fingerprint = RoadCrossSectionEditor.previewFingerprint(resolved, maxSlope);
        if (cachedPreviewLayout == null || cachedPreviewFingerprint != fingerprint) {
            cachedPreviewLayout = RoadCrossSectionEditor.previewLayoutForResolved(resolved, maxSlope);
            cachedPreviewFingerprint = fingerprint;
        }
        renderDimensionSummaryBar(cachedPreviewLayout);
        float availY = ImGui.getContentRegionAvailY();
        float gap = ImGui.getStyle().getItemSpacingY();
        float sectionH = Math.max(80f, (availY - gap) * SECTION_PREVIEW_FRACTION);
        float segmentH = Math.max(72f, availY - gap - sectionH);
        RoadCrossSectionEditor.renderPreviewWithLayout(cachedPreviewLayout, sectionH);
        segmentPreview.render(resolved, fingerprint, segmentH);
    }

    private static void renderDimensionSummaryBar(RoadCrossSectionPreviewRenderer.CrossSectionLayout layout) {
        if (layout == null) {
            return;
        }
        int totalHard = Math.round(layout.totalWidthBlocks());
        int roadW = Math.round(layout.roadBlocks);
        StringBuilder sb = new StringBuilder();
        sb.append(PlotI18n.tr("plugin.road.floating_editor.cross_section.summary_core", totalHard, roadW));
        int sh = Math.round(layout.leftShoulderBlocks);
        int bk = Math.round(layout.leftBikeBlocks);
        int sw = Math.round(layout.leftSidewalkBlocks);
        if (sh > 0) {
            sb.append(" · ").append(PlotI18n.tr("plugin.road.floating_editor.cross_section.summary_shoulder", sh));
        }
        if (bk > 0) {
            sb.append(" · ").append(PlotI18n.tr("plugin.road.floating_editor.cross_section.summary_bike", bk));
        }
        if (sw > 0) {
            sb.append(" · ").append(PlotI18n.tr("plugin.road.floating_editor.cross_section.summary_sidewalk", sw));
        }
        ImGui.textColored(PluginUiColors.HINT_GRAY, sb.toString());
    }

    private void renderQuickPresetCombo(
            RoadUiContext ctx,
            CrossSectionDraftMutator mutator,
            Road targetRoad,
            Runnable beforeMutation) {
        if (ctx == null || ctx.networkManager() == null || mutator == null) {
            return;
        }
        RoadSystemConfig config = ctx.networkManager().getConfig();
        var styles = config != null ? config.getStyles() : null;
        if (styles == null || styles.isEmpty()) {
            return;
        }
        String themeId = config.getRoadThemeId();
        ImGui.setNextItemWidth(ImGui.getContentRegionAvailX());
        if (ImGui.beginCombo("##xs_quick_preset", PlotI18n.tr("plugin.road.floating_editor.cross_section.apply_preset"))) {
            for (var style : styles) {
                String label = PlotI18n.tr("preset.road." + style.id) + "##xs_qp_" + style.id;
                if (ImGui.selectable(label)) {
                    if (beforeMutation != null) {
                        beforeMutation.run();
                    }
                    if (targetRoad != null) {
                        targetRoad.applyStyle(style, themeId);
                    } else if (mutator.draft() != null) {
                        var tempRoad = new Road("__preset_tmp__");
                        tempRoad.applyStyle(style, themeId);
                        CrossSectionDraft presetDraft = CrossSectionDraft.fromRoad(tempRoad, config);
                        mutator.setLaneCount(presetDraft.laneCount());
                        mutator.setDefaultLaneWidth(presetDraft.defaultLaneWidth());
                        mutator.setMaterial(presetDraft.material());
                        mutator.setIncludeShoulder(presetDraft.includeShoulder());
                        mutator.setShoulderWidth(presetDraft.shoulderWidth());
                        mutator.setShoulderMaterial(presetDraft.shoulderMaterial());
                        mutator.setIncludeBikeLane(presetDraft.includeBikeLane());
                        mutator.setBikeLaneWidth(presetDraft.bikeLaneWidth());
                        mutator.setBikeLaneMaterial(presetDraft.bikeLaneMaterial());
                        mutator.setIncludeSidewalk(presetDraft.includeSidewalk());
                        mutator.setSidewalkWidth(presetDraft.sidewalkWidth());
                        mutator.setSidewalkMaterial(presetDraft.sidewalkMaterial());
                        mutator.setLaneDividers(presetDraft.laneDividers());
                        mutator.setCenterLineStyle(presetDraft.centerLineStyle());
                        mutator.setCenterLineSolid(presetDraft.centerLineSolid());
                        mutator.setMarkingMaterial(presetDraft.markingMaterial());
                        mutator.setIncludeMedian(presetDraft.includeMedian());
                        mutator.setMedianHeight(presetDraft.medianHeight());
                        mutator.setMedianMaterial(presetDraft.medianMaterial());
                        mutator.setRoadsideEdgeMode(presetDraft.roadsideEdgeMode());
                        mutator.setFillSlopeRatio(presetDraft.fillSlopeRatio());
                        mutator.setCutSlopeRatio(presetDraft.cutSlopeRatio());
                        mutator.setFillSlopeMaterial(presetDraft.fillSlopeMaterial());
                        mutator.setCutSlopeMaterial(presetDraft.cutSlopeMaterial());
                        mutator.setRetainingWallMaterial(presetDraft.retainingWallMaterial());
                    }
                    invalidate();
                }
            }
            ImGui.endCombo();
        }
        ImGui.spacing();
    }

    private static void beginParamsTabBody(String tabKey) {
        ImGui.beginChild("##xs_tab_body_" + tabKey, 0f, 0f, false);
    }

    private static void endParamsTabBody() {
        ImGui.endChild();
    }

    /** 全部页签标签自然宽度之和（含 Tab 内边距估计）。 */
    private static float measureParamsTabsWidth(boolean includeBridge) {
        float tabExtra = ImGui.getStyle().getFramePaddingX() * 2f
            + ImGui.getStyle().getItemInnerSpacingX()
            + 8f;
        float width = 0f;
        width += tabLabelWidth("plugin.road.floating_editor.cross_section.tab.structure", tabExtra);
        width += tabLabelWidth("plugin.road.floating_editor.cross_section.tab.sidewalks", tabExtra);
        width += tabLabelWidth("plugin.road.floating_editor.cross_section.tab.slope", tabExtra);
        width += tabLabelWidth("plugin.road.floating_editor.cross_section.tab.materials", tabExtra);
        if (includeBridge) {
            width += tabLabelWidth("plugin.road.floating_editor.cross_section.tab.bridge", tabExtra);
        }
        return width;
    }

    private static float tabLabelWidth(String key, float tabExtra) {
        return ImGui.calcTextSize(PlotI18n.tr(key)).x + tabExtra;
    }
}
