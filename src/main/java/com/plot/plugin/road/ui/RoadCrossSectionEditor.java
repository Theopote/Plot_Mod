package com.plot.plugin.road.ui;


import com.plot.ui.component.UIUtils;
import com.plot.plugin.ui.PluginSectionCard;
import com.plot.plugin.ui.PluginUiColors;

import com.plot.core.material.MaterialMix;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadCrossSectionPreviewRenderer;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadParameterInheritance;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.CrossSectionDraft;
import com.plot.plugin.road.model.section.MarkingRules;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionResolver;
import com.plot.utils.PlotI18n;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.ImVec2;
import imgui.flag.ImGuiTreeNodeFlags;

import java.util.Objects;

/**
 * 道路横断面编辑（行车道、路肩、人行道、标线等）。
 */
public final class RoadCrossSectionEditor {
    private RoadCrossSectionEditor() {
    }

    public static void renderPreview(Road road, RoadSystemConfig config) {
        renderPreview(null, road, config);
    }

    /** 设计器左栏等大预览默认高度下限。 */
    private static final float DESIGNER_PREVIEW_MIN_HEIGHT = 168f;

    public static void renderPreview(RoadNetwork network, Road road, RoadSystemConfig config) {
        // 折叠面板内用固定高度，避免吃光下方控件空间。
        renderPreview(network, road, config, DESIGNER_PREVIEW_MIN_HEIGHT);
    }

    /**
     * @param previewHeight 预览图高度；{@code <= 0} 时吃满当前可用高度（设计器左栏）。
     */
    public static void renderPreview(
            RoadNetwork network,
            Road road,
            RoadSystemConfig config,
            float previewHeight) {
        if (road == null) {
            return;
        }
        renderPreviewBody(network, road, config, previewHeight);
    }

    /**
     * 使用已算好的 layout 画预览（设计器拖滑条时复用缓存，避免每帧重解析）。
     */
    public static void renderPreviewWithLayout(
            RoadCrossSectionPreviewRenderer.CrossSectionLayout layout,
            float previewHeight) {
        renderPreviewBodyWithLayout(layout, previewHeight);
    }

    public static void renderPreviewBody(
            RoadNetwork network,
            Road road,
            RoadSystemConfig config,
            float previewHeight) {
        if (road == null) {
            return;
        }
        renderPreviewBodyWithLayout(previewLayoutForRoad(network, road, config), previewHeight);
    }

    static void renderPreviewBodyWithLayout(
            RoadCrossSectionPreviewRenderer.CrossSectionLayout layout,
            float previewHeight) {
        if (layout == null) {
            return;
        }
        float width = ImGui.getContentRegionAvail().x;
        if (width < 40f) {
            return;
        }
        float availY = ImGui.getContentRegionAvail().y;
        float height = previewHeight > 0f
            ? previewHeight
            : Math.max(DESIGNER_PREVIEW_MIN_HEIGHT, availY > 40f ? availY - 4f : DESIGNER_PREVIEW_MIN_HEIGHT);
        ImVec2 origin = ImGui.getCursorScreenPos();
        ImDrawList drawList = ImGui.getWindowDrawList();
        drawList.addRectFilled(
            origin.x,
            origin.y,
            origin.x + width,
            origin.y + height,
            PluginUiColors.PANEL_BG_DARK);
        drawList.addRect(
            origin.x,
            origin.y,
            origin.x + width,
            origin.y + height,
            PluginUiColors.PANEL_BORDER);
        RoadCrossSectionPreviewRenderer.renderMini(
            drawList,
            layout,
            origin.x,
            origin.y,
            width,
            height,
            RoadCrossSectionPreviewRenderer.MiniRenderOptions.quickDesign());
        ImGui.dummy(width, height);
    }

    /**
     * 设计器/编辑区预览布局：用道路当前已解析断面，不用预设 style 快照，
     * 否则改参后面板左侧图不会变。纵坡取有效限值，并汇总分段 override 区间。
     */
    static RoadCrossSectionPreviewRenderer.CrossSectionLayout previewLayoutForRoad(
            Road road,
            RoadSystemConfig config) {
        return previewLayoutForRoad(null, road, config, true);
    }

    static RoadCrossSectionPreviewRenderer.CrossSectionLayout previewLayoutForRoad(
            RoadNetwork network,
            Road road,
            RoadSystemConfig config) {
        return previewLayoutForRoad(network, road, config, true);
    }

    /**
     * @param includeSlopeOverrideBand 为 false 时跳过全网分段纵坡扫描（浮动设计器拖参用）。
     */
    public static RoadCrossSectionPreviewRenderer.CrossSectionLayout previewLayoutForRoad(
            RoadNetwork network,
            Road road,
            RoadSystemConfig config,
            boolean includeSlopeOverrideBand) {
        float designMax = road.getEffectiveMaxSlope(config);
        float min = designMax;
        float max = designMax;
        boolean hasOverrideBand = false;
        if (includeSlopeOverrideBand && network != null) {
            for (String segmentId : road.getSegmentIds()) {
                RoadEdge edge = network.getEdge(segmentId);
                if (edge == null) {
                    continue;
                }
                for (RoadEdge.SlopeOverride override : edge.getSlopeOverrides()) {
                    hasOverrideBand = true;
                    min = Math.min(min, override.maxSlope);
                    max = Math.max(max, override.maxSlope);
                }
            }
        }
        ResolvedCrossSection previewSection = resolvePreviewCrossSection(network, road, config);
        var bridge = com.plot.plugin.road.pipeline.crosssection.ResolvedBridgeStructure
            .resolve(road, config)
            .withCarriagewayWidth(previewSection.carriagewayWidth);
        return RoadCrossSectionPreviewRenderer.CrossSectionLayout.fromResolved(
            previewSection,
            max,
            hasOverrideBand ? min : -1f,
            bridge);
    }

    /**
     * 预览缓存指纹：用道路显式/有效字段快速哈希，避免每帧完整 resolve。
     * 值变化时再走 {@link #previewLayoutForRoad}。
     */
    public static long previewFingerprint(Road road, RoadSystemConfig config) {
        if (road == null) {
            return 0L;
        }
        var carriageway = road.getCrossSection().getCarriageway();
        int width = road.getEffectiveWidth(config);
        int laneCount = carriageway.getEffectiveLaneCount();
        long h = width;
        h = 31 * h + laneCount;
        h = 31 * h + carriageway.getEffectiveDefaultLaneWidth();
        h = 31 * h + Objects.hashCode(carriageway.getDefaultLaneWidth());
        h = 31 * h + road.getEffectiveShoulderWidth(config);
        h = 31 * h + (road.getEffectiveIncludeShoulder(config) ? 1 : 0);
        h = 31 * h + road.getEffectiveBikeLaneWidth(config);
        h = 31 * h + (road.getEffectiveIncludeBikeLane(config) ? 1 : 0);
        h = 31 * h + road.getEffectiveSidewalkWidth(config);
        h = 31 * h + (road.getEffectiveIncludeSidewalk(config) ? 1 : 0);
        h = 31 * h + (road.getIncludeMedian() != null && road.getIncludeMedian() ? 1 : 0);
        h = 31 * h + (road.getMedianWidth() != null ? road.getMedianWidth() : 0);
        h = 31 * h + (road.getMedianHeight() != null
            ? road.getMedianHeight()
            : road.getCrossSection().getMedian().getEffectiveHeight());
        // 与 ResolvedCrossSection 一致：null 继承全局，避免指纹把「继承开启」当成关闭而不刷新预览。
        boolean laneDividers = MarkingRules.resolveLaneDividers(
            road.getCrossSection().getMarkings(), laneCount, config);
        CenterLineStyle centerLineStyle = MarkingRules.resolveCenterLineStyle(
            road.getCrossSection().getMarkings(), config, laneCount);
        boolean centerLineSolid = MarkingRules.resolveCenterLineSolid(
            road.getCrossSection().getMarkings(), centerLineStyle, config);
        h = 31 * h + (laneDividers ? 1 : 0);
        h = 31 * h + Objects.hashCode(centerLineStyle);
        h = 31 * h + (centerLineSolid ? 1 : 0);
        h = 31 * h + (road.getEffectiveIncludeSlopeBatter(config) ? 1 : 0);
        h = 31 * h + road.getEffectiveRoadsideEdgeMode(config).ordinal();
        h = 31 * h + Float.floatToIntBits(road.getEffectiveFillSlopeRatio(config));
        h = 31 * h + Float.floatToIntBits(road.getEffectiveCutSlopeRatio(config));
        h = 31 * h + Float.floatToIntBits(road.getEffectiveMaxSlope(config));
        h = 31 * h + Objects.hashCode(road.getGenerateBridgePillars());
        h = 31 * h + Double.hashCode(road.getEffectiveBridgePierSpacingBlocks(config));
        h = 31 * h + Objects.hashCode(road.getBridgePierStyle());
        h = 31 * h + Objects.hashCode(road.getBridgePierDiameterBlocks());
        h = 31 * h + Objects.hashCode(road.getBridgePierOffsetBlocks());
        h = 31 * h + Objects.hashCode(road.getIncludeBridgeGuardrail());
        h = 31 * h + road.getEffectiveBridgeGuardrailHeightBlocks(config);
        h = 31 * h + Objects.hashCode(road.getEffectiveBridgeGuardrailMaterial(config));
        h = 31 * h + Objects.hashCode(road.getEffectiveBridgePierMaterial(config));
        h = 31 * h + Objects.hashCode(road.getEffectiveFillSlopeMaterial(config));
        h = 31 * h + Objects.hashCode(road.getEffectiveCutSlopeMaterial(config));
        h = 31 * h + Objects.hashCode(road.getEffectiveRetainingWallMaterial(config));
        h = 31 * h + Objects.hashCode(road.getStreetlightSpacing());
        h = 31 * h + Objects.hashCode(road.getCrossSection().getStreetFurniture().getRoadLampPlacement());
        h = 31 * h + com.plot.plugin.road.pipeline.crosssection.ResolvedBridgeStructure.resolve(road, config).hashCode();
        // 用 resolve 后的有效材质内容哈希：继承全局时改配置也会刷新；勿用 MaterialMix 身份哈希。
        ResolvedCrossSection effective = road.getCrossSection() != null
            ? road.getCrossSection().resolve(config)
            : ResolvedCrossSection.fromConfig(config);
        h = 31 * h + materialMixFingerprint(effective.carriagewayMaterial);
        h = 31 * h + Objects.hashCode(effective.sidewalkMaterial);
        h = 31 * h + Objects.hashCode(effective.shoulderMaterial);
        h = 31 * h + Objects.hashCode(effective.bikeLaneMaterial);
        h = 31 * h + Objects.hashCode(effective.medianMaterial);
        h = 31 * h + Objects.hashCode(effective.markingMaterial);
        for (int w : carriageway.resolveLaneWidths()) {
            h = 31 * h + w;
        }
        return h;
    }

    /** 桩号断面草稿预览布局（不含桥梁家具）。 */
    public static RoadCrossSectionPreviewRenderer.CrossSectionLayout previewLayoutForDraft(
            CrossSectionDraft draft,
            RoadSystemConfig config) {
        if (draft == null) {
            return RoadCrossSectionPreviewRenderer.CrossSectionLayout.fromResolved(
                ResolvedCrossSection.fromConfig(config), 10f, -1f, null);
        }
        ResolvedCrossSection resolved = ResolvedCrossSection.resolve(draft.toCrossSection(), config);
        float maxSlope = draft.maxSlope() > 0f ? draft.maxSlope() : config.getMaxSlope();
        return RoadCrossSectionPreviewRenderer.CrossSectionLayout.fromResolved(
            resolved, maxSlope, -1f, null);
    }

    /** 已解析断面预览布局（平滑插值播放头等）。 */
    public static RoadCrossSectionPreviewRenderer.CrossSectionLayout previewLayoutForResolved(
            ResolvedCrossSection resolved,
            float maxSlope) {
        ResolvedCrossSection section = resolved != null
            ? resolved
            : ResolvedCrossSection.fromConfig(null);
        float slope = maxSlope > 0f ? maxSlope : 10f;
        return RoadCrossSectionPreviewRenderer.CrossSectionLayout.fromResolved(
            section, slope, -1f, null);
    }

    /** 已解析断面预览指纹。 */
    public static long previewFingerprint(ResolvedCrossSection resolved, float maxSlope) {
        if (resolved == null) {
            return 0L;
        }
        long h = resolved.carriagewayWidth;
        h = 31 * h + resolved.laneCount;
        h = 31 * h + resolved.shoulderWidth;
        h = 31 * h + (resolved.includeShoulder ? 1 : 0);
        h = 31 * h + resolved.bikeLaneWidth;
        h = 31 * h + (resolved.includeBikeLane ? 1 : 0);
        h = 31 * h + resolved.sidewalkWidth;
        h = 31 * h + (resolved.includeSidewalk ? 1 : 0);
        h = 31 * h + (resolved.includeMedian ? 1 : 0);
        h = 31 * h + resolved.medianWidth;
        h = 31 * h + resolved.medianHeight;
        h = 31 * h + Objects.hashCode(resolved.streetlightSpacing);
        h = 31 * h + Objects.hashCode(resolved.roadLampPlacement);
        h = 31 * h + (resolved.laneDividers ? 1 : 0);
        h = 31 * h + Objects.hashCode(resolved.centerLineStyle);
        h = 31 * h + (resolved.centerLineSolid ? 1 : 0);
        h = 31 * h + Objects.hashCode(resolved.roadsideEdgeMode());
        h = 31 * h + Float.floatToIntBits(resolved.fillSlopeRatio);
        h = 31 * h + Float.floatToIntBits(resolved.cutSlopeRatio);
        h = 31 * h + Float.floatToIntBits(maxSlope);
        h = 31 * h + materialMixFingerprint(resolved.carriagewayMaterial);
        h = 31 * h + Objects.hashCode(resolved.sidewalkMaterial);
        h = 31 * h + Objects.hashCode(resolved.shoulderMaterial);
        h = 31 * h + Objects.hashCode(resolved.bikeLaneMaterial);
        h = 31 * h + Objects.hashCode(resolved.medianMaterial);
        h = 31 * h + Objects.hashCode(resolved.markingMaterial);
        h = 31 * h + Objects.hashCode(resolved.fillSlopeMaterial);
        h = 31 * h + Objects.hashCode(resolved.cutSlopeMaterial);
        h = 31 * h + Objects.hashCode(resolved.retainingWallMaterial);
        for (int w : resolved.laneWidths) {
            h = 31 * h + w;
        }
        return h;
    }

    /** 桩号断面草稿预览指纹。 */
    public static long previewFingerprint(CrossSectionDraft draft) {
        if (draft == null) {
            return 0L;
        }
        long h = draft.width();
        h = 31 * h + draft.laneCount();
        h = 31 * h + draft.defaultLaneWidth();
        h = 31 * h + draft.shoulderWidth();
        h = 31 * h + (draft.includeShoulder() ? 1 : 0);
        h = 31 * h + draft.bikeLaneWidth();
        h = 31 * h + (draft.includeBikeLane() ? 1 : 0);
        h = 31 * h + draft.sidewalkWidth();
        h = 31 * h + (draft.includeSidewalk() ? 1 : 0);
        h = 31 * h + (draft.includeMedian() ? 1 : 0);
        h = 31 * h + draft.medianWidth();
        h = 31 * h + draft.medianHeight();
        h = 31 * h + draft.streetlightSpacing();
        h = 31 * h + Objects.hashCode(draft.roadLampPlacement());
        h = 31 * h + (draft.laneDividers() ? 1 : 0);
        h = 31 * h + Objects.hashCode(draft.centerLineStyle());
        h = 31 * h + (draft.centerLineSolid() ? 1 : 0);
        h = 31 * h + Objects.hashCode(draft.roadsideEdgeMode());
        h = 31 * h + Float.floatToIntBits(draft.fillSlopeRatio());
        h = 31 * h + Float.floatToIntBits(draft.cutSlopeRatio());
        h = 31 * h + Float.floatToIntBits(draft.maxSlope());
        h = 31 * h + materialMixFingerprint(draft.material());
        h = 31 * h + Objects.hashCode(draft.sidewalkMaterial());
        h = 31 * h + Objects.hashCode(draft.shoulderMaterial());
        h = 31 * h + Objects.hashCode(draft.bikeLaneMaterial());
        h = 31 * h + Objects.hashCode(draft.medianMaterial());
        h = 31 * h + Objects.hashCode(draft.markingMaterial());
        h = 31 * h + Objects.hashCode(draft.fillSlopeMaterial());
        h = 31 * h + Objects.hashCode(draft.cutSlopeMaterial());
        h = 31 * h + Objects.hashCode(draft.retainingWallMaterial());
        for (int w : draft.resolveLaneWidths()) {
            h = 31 * h + w;
        }
        return h;
    }

    /** 按主/点缀材质与比例哈希，避免 {@link MaterialMix} 无 equals/hashCode 时用身份导致指纹不刷新。 */
    static long materialMixFingerprint(MaterialMix mix) {
        if (mix == null) {
            return 0L;
        }
        long h = Objects.hashCode(mix.getPrimaryMaterial());
        h = 31 * h + Objects.hashCode(mix.getAccentMaterial());
        h = 31 * h + Float.floatToIntBits(mix.getAccentRatio());
        return h;
    }

    /**
     * 典型（道路默认）横断面解析，供「横断面设计器」预览：始终反映正在编辑的典型断面。
     * 有桩号变截面时不要用这个方法去看中点生效断面——那是 {@link #resolvePreviewCrossSection}。
     */
    public static ResolvedCrossSection resolveTypicalPreviewCrossSection(
            Road road,
            RoadSystemConfig config) {
        if (road == null) {
            return ResolvedCrossSection.fromConfig(config);
        }
        return road.getCrossSection() != null
            ? road.getCrossSection().resolve(config)
            : ResolvedCrossSection.fromConfig(config);
    }

    /**
     * 概览/迷你预览：有可变断面时用道路中点桩号的解析结果，否则道路默认断面。
     * 编辑典型断面的浮动设计器应使用 {@link #resolveTypicalPreviewCrossSection} /
     * {@link #previewLayoutForTypicalRoad}，否则改参后预览看起来「不动」。
     */
    public static ResolvedCrossSection resolvePreviewCrossSection(
            RoadNetwork network,
            Road road,
            RoadSystemConfig config) {
        if (road == null) {
            return ResolvedCrossSection.fromConfig(config);
        }
        if (network != null && VariableCrossSectionResolver.hasVariableSections(road)) {
            double length = RoadPlanGeometry.canonicalLength(network, road);
            double station = Math.max(0.0, length * 0.5);
            return VariableCrossSectionResolver.resolve(network, road, station, config);
        }
        return resolveTypicalPreviewCrossSection(road, config);
    }

    /**
     * 典型断面预览布局（忽略桩号变截面中点解析）。
     */
    public static RoadCrossSectionPreviewRenderer.CrossSectionLayout previewLayoutForTypicalRoad(
            Road road,
            RoadSystemConfig config) {
        float designMax = road != null ? road.getEffectiveMaxSlope(config) : 10f;
        ResolvedCrossSection previewSection = resolveTypicalPreviewCrossSection(road, config);
        var bridge = com.plot.plugin.road.pipeline.crosssection.ResolvedBridgeStructure
            .resolve(road, config)
            .withCarriagewayWidth(previewSection.carriagewayWidth);
        return RoadCrossSectionPreviewRenderer.CrossSectionLayout.fromResolved(
            previewSection,
            designMax,
            -1f,
            bridge);
    }

    public static void renderPresetButtons(RoadUiContext ctx, Road road, Runnable onChanged) {
        RoadPresetCards.renderForRoad(ctx, road, onChanged);
    }


    /**
     * Edit Tab ROAD-LEVEL：横断面 / 材质 / 附属设施三个折叠区。
     */
    public static void renderRoadLevelCollapsibles(RoadUiContext ctx, Road road, Runnable onHistory) {
        if (road == null) {
            return;
        }
        RoadSystemConfig config = ctx.networkManager().getConfig();
        CrossSectionDraftMutator mutator = CrossSectionDraftMutator.forRoad(road, config, onHistory);
        CrossSectionDraftEditorOptions options = CrossSectionDraftEditorOptions.roadEdit();

        if (ImGui.button(PlotI18n.tr("plugin.road.inherit_all_defaults") + "##inherit_all")) {
            if (onHistory != null) {
                onHistory.run();
            }
            road.inheritAllDefaults();
        }
        if (ImGui.isItemHovered()) {
            UIUtils.setTooltip(PlotI18n.tr("hint.plot.road.inherit_all_defaults"));
        }
        ImGui.spacing();

        if (RoadParameterInheritance.inheritsAny(road)) {
            RoadUiWidgets.textWrappedColored(PluginUiColors.ACCENT_BLUE, PlotI18n.tr("plugin.road.inheritance_mode_active"));
            if (ImGui.isItemHovered()) {
                UIUtils.setTooltip(PlotI18n.tr("hint.plot.road.inheritance_mode_active"));
            }
        } else {
            RoadUiWidgets.textWrappedColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.road.explicit_params_mode"));
            if (ImGui.isItemHovered()) {
                UIUtils.setTooltip(PlotI18n.tr("hint.plot.road.explicit_params_mode"));
            }
        }
        ImGui.spacing();

        PluginSectionCard.render(
            "##road_cs_edit_cross_section",
            PlotI18n.tr("plugin.road.edit_cross_section"),
            null,
            PluginSectionCard.SectionTone.LEVEL_0,
            true,
            () -> {
                RoadThemeSelector.renderForRoad(road, config, onHistory);
                ImGui.spacing();
                renderPreview(road, config);
                renderPresetButtons(ctx, road, null);
                CrossSectionDraftEditor.renderCrossSection(ctx, mutator, options);
            });
        PluginSectionCard.render(
            "##road_cs_edit_materials",
            PlotI18n.tr("plugin.road.edit_materials"),
            null,
            PluginSectionCard.SectionTone.NEUTRAL,
            true,
            () -> CrossSectionDraftEditor.renderMaterials(ctx, mutator, options));
        PluginSectionCard.render(
            "##road_cs_edit_furniture",
            PlotI18n.tr("plugin.road.edit_furniture"),
            null,
            PluginSectionCard.SectionTone.NEUTRAL,
            false,
            () -> CrossSectionDraftEditor.renderFurniture(ctx, mutator, options));
        PluginSectionCard.render(
            "##road_cs_edit_bridge_structure",
            PlotI18n.tr("plugin.road.edit_bridge_structure"),
            null,
            PluginSectionCard.SectionTone.NEUTRAL,
            false,
            () -> BridgeStructureControls.renderRoadOverride(ctx, road, onHistory));
    }
}
