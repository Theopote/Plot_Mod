package com.plot.plugin.earthwork.ui;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.WorldProjectionSnapshot;
import com.plot.core.geometry.PolygonRegionUtils;
import com.plot.core.geometry.RegionGeometry;
import com.plot.core.geometry.shapes.FreeDrawPath;
import com.plot.core.geometry.shapes.LineShape;
import com.plot.core.geometry.shapes.PolylineShape;
import com.plot.core.model.Shape;
import com.plot.core.plugin.PluginManager;
import com.plot.plugin.RoadSystemPlugin;
import com.plot.plugin.building.model.BuildingFootprint;
import com.plot.plugin.earthwork.*;
import com.plot.plugin.earthwork.design.GradingSurfaceResolver;
import com.plot.plugin.earthwork.design.RoadCorridorBaker;
import com.plot.plugin.earthwork.geometry.EarthworkGeometryUtils;
import com.plot.plugin.earthwork.grading.ZoneOverlapAnalyzer;
import com.plot.plugin.earthwork.terrain.TerrainSnapshot;
import com.plot.plugin.earthwork.model.*;
import com.plot.plugin.road.earthwork.RoadEarthworkSurfaceSampler;
import com.plot.plugin.ui.PluginSectionCard;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.component.UIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImBoolean;
import imgui.type.ImInt;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;


/** 土方编辑 Tab：区域几何、分区与坡面设置。 */
public final class EarthworkEditPanel {
    private static final String EW_SECTION = "plugin.earthwork.ui.section.";
    private static final float HEIGHT_INPUT_WIDTH = 72f;

    private final EarthworkUiContext ctx;
    private final imgui.type.ImString flatHeightInput = new imgui.type.ImString(16);
    private String flatHeightInputRegion = "";
    private Integer flatDisplayedHeight;

    public EarthworkEditPanel(EarthworkUiContext ctx) {
        this.ctx = ctx;
    }

    public void render() {
        EarthworkUiWidgets.renderRegionSelector(ctx);
        ImGui.spacing();

        GradingRegion region = ctx.project().getRegion(ctx.selectedRegionId());
        if (region == null) {
            EarthworkUiWidgets.textWrappedColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.earthwork.select_region_hint"));
            return;
        }

        renderSelectedZoneOverlapWarnings(region.getId());

        sectionCard("##ew_edit_surface", "surface", surfaceSummary(region),
            PluginSectionCard.SectionTone.LEVEL_0, true, () -> {
            renderSurfaceModeSettings(region);
            renderZoneTypeSettings(region);
        });
        sectionCard("##ew_edit_boundary", "boundary", boundarySummary(region),
            PluginSectionCard.SectionTone.LEVEL_1, true, () ->
            renderZoneEdgeBoundary(region));
        sectionCard("##ew_edit_edge_details", "edge_details", edgeDetailsSummary(region),
            PluginSectionCard.SectionTone.NEUTRAL, false, () ->
            renderZoneEdgeDetails(region));
        sectionCard("##ew_edit_materials", "materials", materialsSummary(region),
            PluginSectionCard.SectionTone.NEUTRAL, true, () ->
            renderMaterials(region));
        sectionCard("##ew_edit_holes", "region_geometry", holesSummary(region),
            PluginSectionCard.SectionTone.NEUTRAL, false, () ->
            renderRegionGeometrySettings(region));
        renderSiteLevelSettingsSection();
        renderInlinePreviewRefreshButton(region);
    }

    private void renderInlinePreviewRefreshButton(GradingRegion region) {
        if (ctx.previewManager().hasValidPreview()) {
            return;
        }
        boolean busy = ctx.host().placement().isBusy()
            || ctx.previewManager().getPreviewState() == com.plot.plugin.earthwork.manager.EarthworkPreviewState.CALCULATING;
        boolean missingHeight = EarthworkUiPresentation.missingManualHeight(region);
        String key = ctx.previewManager().hasCachedPreview()
            ? "plugin.earthwork.recalculate_preview"
            : "plugin.earthwork.calc_preview";
        ImGui.spacing();
        ImGui.beginDisabled(busy || missingHeight);
        if (ImGui.button(PlotI18n.tr(key) + "##ew_edit_refresh_preview", ImGui.getContentRegionAvailX(), 0)) {
            ctx.recalculatePreview();
        }
        ImGui.endDisabled();
    }

    private String surfaceSummary(GradingRegion region) {
        GradingZone zone = ctx.project().getZone(region.getId());
        if (zone == null) {
            return null;
        }
        String modeLabel = region.getSurfaceMode().label();
        if (region.getSurfaceMode() == GradingSurfaceMode.LEVEL_PAD) {
            if (region.isAutoBalance()) {
                return modeLabel + " · " + PlotI18n.tr("plugin.earthwork.auto_balance");
            }
            Integer y = region.getManualTargetElevation();
            return y != null ? modeLabel + " · Y=" + y : modeLabel;
        }
        if (region.getSurfaceMode() == GradingSurfaceMode.SINGLE_SLOPE_PLANE) {
            return modeLabel + " · " + region.getSlopePitchRatio() + ":1";
        }
        return modeLabel;
    }

    private String boundarySummary(GradingRegion region) {
        GradingZone zone = ctx.project().getZone(region.getId());
        if (zone == null) {
            return null;
        }
        return PlotI18n.tr(zone.getEdgeSettings().getDefaultTreatment().i18nKey());
    }

    private String edgeDetailsSummary(GradingRegion region) {
        GradingZone zone = ctx.project().getZone(region.getId());
        if (zone == null) {
            return null;
        }
        ZoneEdgeSettings s = zone.getEdgeSettings();
        String base = s.getCutSlopePitchRatio() + ":1 / " + s.getFillSlopePitchNumerator() + ":" + s.getFillSlopePitchDenominator();
        int overrides = s.getEdgeOverrides().size();
        if (overrides > 0) {
            return base + " · " + PlotI18n.tr("plugin.earthwork.ui.summary_overrides", overrides);
        }
        return base;
    }

    private String materialsSummary(GradingRegion region) {
        String cut = region.getCutExposeMaterial();
        String cutText = (cut == null || cut.isBlank())
            ? PlotI18n.tr("plugin.earthwork.cut_surface_keep")
            : EarthworkUiWidgets.shortBlockName(cut);
        String fill = region.getFillMaterial();
        String fillText = EarthworkUiWidgets.shortBlockName(
            (fill == null || fill.isBlank()) ? GradingRegion.DEFAULT_FILL_MATERIAL : fill);
        return cutText + " / " + fillText;
    }

    private String holesSummary(GradingRegion region) {
        int count = region.getHoles().size();
        return count > 0 ? PlotI18n.tr("plugin.earthwork.ui.summary_holes", count) : null;
    }

    private static void sectionCard(
            String id,
            String titleKey,
            String summaryOrNull,
            PluginSectionCard.SectionTone tone,
            boolean defaultOpen,
            Runnable body) {
        PluginSectionCard.render(
            id,
            PlotI18n.tr(EW_SECTION + titleKey),
            summaryOrNull,
            tone,
            defaultOpen,
            body);
    }

    private void renderMaterials(GradingRegion region) {
        EarthworkUiWidgets.renderCutExposeMaterialSettings(ctx, region);
        EarthworkUiWidgets.renderMaterialButton(
            ctx,
            PlotI18n.tr("plugin.earthwork.fill_material"),
            region.getFillMaterial(),
            blockId -> {
                ctx.projectHistory().push(ctx.project());
                region.setFillMaterial(blockId);
                ctx.invalidatePreview();
            },
            GradingRegion.DEFAULT_FILL_MATERIAL);
    }

    private void renderSurfaceModeSettings(GradingRegion region) {
        GradingZone zone = ctx.project().getZone(region.getId());
        if (zone == null) {
            return;
        }
        EarthworkTerrainTask current = EarthworkTerrainTask.fromZone(zone);
        if (EarthworkUiWidgets.labeledBeginCombo(PlotI18n.tr("plugin.earthwork.task_label"), "ew_task", PlotI18n.tr(current.i18nKey()))) {
            for (EarthworkTerrainTask task : EarthworkTerrainTask.values()) {
                if (ImGui.selectable(PlotI18n.tr(task.i18nKey()), current == task) && current != task) {
                    ctx.projectHistory().push(ctx.project());
                    task.applyTo(zone);
                    initializeSurfaceDefaults(region, region.getSurfaceMode());
                    ctx.invalidatePreview();
                }
            }
            ImGui.endCombo();
        }
        current = EarthworkTerrainTask.fromZone(zone);
        List<GradingSurfaceMode> modes = current.surfaceModes();
        if (modes.size() > 1) {
            GradingSurfaceMode existing = region.getSurfaceMode();
            String label = modes.contains(existing) ? existing.label()
                : PlotI18n.tr("plugin.earthwork.legacy_surface_preserved", existing.label());
            if (EarthworkUiWidgets.labeledBeginCombo(PlotI18n.tr("plugin.earthwork.task_method"), "ew_task_method", label)) {
                for (GradingSurfaceMode mode : modes) {
                    if (ImGui.selectable(mode.label(), existing == mode) && existing != mode) {
                        ctx.projectHistory().push(ctx.project());
                        EarthworkTerrainTask.applySurfaceMode(zone, mode);
                        initializeSurfaceDefaults(region, mode);
                        ctx.invalidatePreview();
                    }
                }
                ImGui.endCombo();
            }
            if (current == EarthworkTerrainTask.FOLLOW_TERRAIN) {
                EarthworkUiWidgets.textWrappedColored(
                    PluginUiColors.HINT_GRAY,
                    PlotI18n.tr("hint.plot.earthwork.follow_terrain_method"));
            }
        }
        if (!zone.getType().isSupportedInMvp()) {
            renderPhaseCZoneSettings(zone);
            return;
        }
        switch (region.getSurfaceMode()) {
            case LEVEL_PAD -> renderFlatSurfaceSettings(region);
            case SINGLE_SLOPE_PLANE -> renderFixedSlopeSettings(region);
            case THREE_POINT_PLANE -> renderThreePointSurfaceSettings(region);
            case BEST_FIT_PLANE, DRAINAGE_SURFACE -> renderFitSlopeSettings(region);
            case MATCH_EXISTING -> renderMatchExistingSettings(region);
            case MULTI_PLANE -> renderMultiPlaneSettings(region);
        }
    }

    private void renderMatchExistingSettings(GradingRegion region) {
        GradingZone zone = ctx.project().getZone(region.getId());
        if (zone == null) {
            return;
        }
        DesignSurface surface = zone.getDesignSurface();
        int[] offset = {surface.getVerticalOffset()};
        boolean offsetChanged = ImGui.sliderInt(PlotI18n.tr("plugin.earthwork.vertical_offset"), offset, -64, 128,
            PlotI18n.tr("plugin.earthwork.vertical_offset_value", offset[0]));
        if (ImGui.isItemActivated()) {
            ctx.projectHistory().push(ctx.project());
        }
        if (offsetChanged) {
            surface.setVerticalOffset(offset[0]);
            zone.syncDesignSurfaceToRegion();
            ctx.invalidatePreview();
        }
        EarthworkUiWidgets.textWrappedColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.earthwork.match_existing_hint"));
    }

    private void renderMultiPlaneSettings(GradingRegion region) {
        GradingZone zone = ctx.project().getZone(region.getId());
        if (zone == null) {
            return;
        }
        int facetCount = zone.getDesignSurface().getFacets().size();
        ImGui.text(PlotI18n.tr("plugin.earthwork.multi_plane_facet_count", facetCount));
        EarthworkUiWidgets.textWrappedColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.earthwork.multi_plane_hint"));
    }

    private void renderZoneTypeSettings(GradingRegion region) {
        GradingZone zone = ctx.project().getZone(region.getId());
        if (zone == null) {
            return;
        }
        renderPlayerHeightLock(zone);

        if (ctx.project().getRegionCount() < 2) {
            return;
        }
        int[] priority = {zone.getPriority()};
        boolean priorityChanged = ImGui.sliderInt(PlotI18n.tr("plugin.earthwork.zone_priority"), priority, 0, 200, "%d");
        if (ImGui.isItemActivated()) {
            ctx.projectHistory().push(ctx.project());
        }
        if (priorityChanged) {
            zone.setPriority(priority[0]);
            ctx.invalidatePreview();
        }
    }

    private void renderPlayerHeightLock(GradingZone zone) {
        if (zone.getType().locksDesignElevation()) {
            ImGui.textColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.earthwork.height_locked_hint." + zone.getType().name().toLowerCase()));
            return;
        }
        ImBoolean auto = new ImBoolean(zone.isAutoAdjustElevation());
        if (ImGui.checkbox(PlotI18n.tr("plugin.earthwork.auto_adjust_height"), auto)) {
            ctx.projectHistory().push(ctx.project());
            int range = Math.max(1, zone.getMaxAutoAdjustment());
            zone.setAutoAdjustElevation(auto.get(), range);
            ctx.invalidatePreview();
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.auto_adjust_elevation");
        if (!zone.isAutoAdjustElevation()) {
            return;
        }
        int[] max = {Math.max(1, zone.getMaxAutoAdjustment())};
        boolean maxChanged = ImGui.sliderInt(PlotI18n.tr("plugin.earthwork.max_auto_adjust"), max, 1, 16, "±%d");
        if (ImGui.isItemActivated()) {
            ctx.projectHistory().push(ctx.project());
        }
        if (maxChanged) {
            zone.setAutoAdjustElevation(true, max[0]);
            ctx.invalidatePreview();
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.max_auto_adjustment");
    }

    private void renderPhaseCZoneSettings(GradingZone zone) {
        if (zone.getType() == GradingZoneType.BUILDING_PAD) {
            renderBuildingPadSettings(zone);
        } else if (zone.getType() == GradingZoneType.EXCAVATION_PIT) {
            renderExcavationPitSettings(zone);
        } else if (zone.getType() == GradingZoneType.TERRAIN_FIT
            || zone.getType() == GradingZoneType.LANDSCAPE) {
            if (zone.getDesignSurface().hasBakedElevation()) {
                ImGui.text(PlotI18n.tr(
                    "plugin.earthwork.baked_samples",
                    zone.getDesignSurface().getBakedElevationGrid().sampleCount()));
            } else {
                renderFitSlopeSettings(zone.getRegion());
            }
        } else if (zone.getType() == GradingZoneType.ROAD_CORRIDOR) {
            renderRoadCorridorSettings(zone);
        }
    }

    /** 边界处理：画布着色、图例与默认策略（标题由 Section Card 承担）。 */
    private void renderZoneEdgeBoundary(GradingRegion region) {
        GradingZone zone = ctx.project().getZone(region.getId());
        if (zone == null) {
            return;
        }
        ZoneEdgeSettings settings = zone.getEdgeSettings();
        ctx.showEdgeTreatmentOverlayRef().set(ctx.config().isShowEdgeTreatmentOverlay());
        if (ImGui.checkbox(PlotI18n.tr("plugin.earthwork.edge_show_canvas_overlay"), ctx.showEdgeTreatmentOverlayRef())) {
            ctx.config().setShowEdgeTreatmentOverlay(ctx.showEdgeTreatmentOverlayRef().get());
            ctx.config().save();
        }
        renderEdgeTreatmentLegend();

        EdgeTreatment[] treatments = EdgeTreatment.values();
        String[] treatmentLabels = new String[treatments.length];
        int defaultIndex = settings.getDefaultTreatment().ordinal();
        for (int i = 0; i < treatments.length; i++) {
            treatmentLabels[i] = PlotI18n.tr(treatments[i].i18nKey());
            if (treatments[i] == settings.getDefaultTreatment()) {
                defaultIndex = i;
            }
        }
        ImInt treatmentIndex = new ImInt(defaultIndex);
        if (EarthworkUiWidgets.labeledCombo(PlotI18n.tr("plugin.earthwork.edge_default_treatment"), "ew_edge_default", treatmentIndex, treatmentLabels)) {
            int picked = treatmentIndex.get();
            if (picked >= 0 && picked < treatments.length) {
                ctx.projectHistory().push(ctx.project());
                settings.setDefaultTreatment(treatments[picked]);
                ctx.invalidatePreview();
            }
        }
    }

    /** 边坡细节与逐边覆盖（标题由 Section Card 承担）。 */
    private void renderZoneEdgeDetails(GradingRegion region) {
        GradingZone zone = ctx.project().getZone(region.getId());
        if (zone == null) {
            return;
        }
        ZoneEdgeSettings settings = zone.getEdgeSettings();
        EdgeTreatment[] treatments = EdgeTreatment.values();
        String[] treatmentLabels = new String[treatments.length];
        for (int i = 0; i < treatments.length; i++) {
            treatmentLabels[i] = PlotI18n.tr(treatments[i].i18nKey());
        }

        int[] cutPitch = {settings.getCutSlopePitchRatio()};
        boolean cutPitchChanged = ImGui.sliderInt(PlotI18n.tr("plugin.earthwork.edge_cut_slope_pitch"), cutPitch, 1, 16, "%d:1");
        if (ImGui.isItemActivated()) {
            ctx.projectHistory().push(ctx.project());
        }
        if (cutPitchChanged) {
            settings.setCutSlopePitchRatio(cutPitch[0]);
            ctx.invalidatePreview();
        }

        int[] fillNumerator = {settings.getFillSlopePitchNumerator()};
        int[] fillDenominator = {settings.getFillSlopePitchDenominator()};
        boolean fillNumChanged = ImGui.sliderInt(
            PlotI18n.tr("plugin.earthwork.edge_fill_slope_run"), fillNumerator, 1, 16,
            PlotI18n.tr("plugin.earthwork.ui.slider_blocks", fillNumerator[0]));
        if (ImGui.isItemActivated()) {
            ctx.projectHistory().push(ctx.project());
        }
        boolean fillDenChanged = ImGui.sliderInt(
            PlotI18n.tr("plugin.earthwork.edge_fill_slope_rise"), fillDenominator, 1, 16,
            PlotI18n.tr("plugin.earthwork.ui.slider_blocks", fillDenominator[0]));
        if (ImGui.isItemActivated()) {
            ctx.projectHistory().push(ctx.project());
        }
        if (fillNumChanged || fillDenChanged) {
            settings.setFillSlopePitchNumerator(fillNumerator[0]);
            settings.setFillSlopePitchDenominator(fillDenominator[0]);
            ctx.invalidatePreview();
        }
        ImGui.textDisabled(PlotI18n.tr(
            "plugin.earthwork.edge_fill_slope_ratio",
            fillNumerator[0],
            fillDenominator[0]));

        int[] maxReach = {settings.getMaximumReachBlocks()};
        boolean maxReachChanged = ImGui.sliderInt(
            PlotI18n.tr("plugin.earthwork.edge_max_reach"), maxReach, 0, 32,
            PlotI18n.tr("plugin.earthwork.ui.slider_blocks", maxReach[0]));
        if (ImGui.isItemActivated()) {
            ctx.projectHistory().push(ctx.project());
        }
        if (maxReachChanged) {
            settings.setMaximumReachBlocks(maxReach[0]);
            ctx.invalidatePreview();
        }

        int[] benchWidth = {settings.getBenchWidthBlocks()};
        boolean benchWidthChanged = ImGui.sliderInt(
            PlotI18n.tr("plugin.earthwork.edge_bench_width"), benchWidth, 0, 16,
            PlotI18n.tr("plugin.earthwork.ui.slider_blocks", benchWidth[0]));
        if (ImGui.isItemActivated()) {
            ctx.projectHistory().push(ctx.project());
        }
        if (benchWidthChanged) {
            settings.setBenchWidthBlocks(benchWidth[0]);
            ctx.invalidatePreview();
        }

        if (settings.getDefaultTreatment() == EdgeTreatment.RETAINING_WALL
            || hasRetainingWallEdgeOverride(settings)) {
            ImBoolean useZoneFill = new ImBoolean(settings.isUseLinkedZoneFillMaterial());
            if (ImGui.checkbox(PlotI18n.tr("plugin.earthwork.edge_use_zone_fill_material"), useZoneFill)) {
                ctx.projectHistory().push(ctx.project());
                settings.setUseLinkedZoneFillMaterial(useZoneFill.get());
                ctx.invalidatePreview();
            }
            if (!settings.isUseLinkedZoneFillMaterial()) {
                EarthworkUiWidgets.renderWallPresets(settings.getWallMaterial(), blockId -> {
                    ctx.projectHistory().push(ctx.project());
                    settings.setWallMaterial(blockId);
                    ctx.invalidatePreview();
                });
                EarthworkUiWidgets.renderMaterialButton(ctx, PlotI18n.tr("plugin.earthwork.edge_wall_material"), settings.getWallMaterial(),
                    blockId -> {
                        ctx.projectHistory().push(ctx.project());
                        settings.setWallMaterial(blockId);
                        ctx.invalidatePreview();
                    });
            }
        }

        renderBoundaryEdgeOverrides(region, zone, settings, treatments, treatmentLabels);
    }

    private static boolean hasRetainingWallEdgeOverride(ZoneEdgeSettings settings) {
        for (BoundaryEdgeOverride override : settings.getEdgeOverrides()) {
            if (override != null && override.getTreatment() == EdgeTreatment.RETAINING_WALL) {
                return true;
            }
        }
        return false;
    }

    private void renderEdgeTreatmentLegend() {
        boolean narrow = EarthworkUiLayout.isNarrowPanel();
        EdgeTreatment[] treatments = EdgeTreatment.values();
        for (int i = 0; i < treatments.length; i++) {
            EdgeTreatment treatment = treatments[i];
            if (i > 0 && !narrow) {
                ImGui.sameLine();
            }
            ImGui.textColored(
                EarthworkEdgeTreatmentColors.colorFor(treatment),
                "■ " + PlotI18n.tr(treatment.i18nKey()));
        }
    }

    private void renderBoundaryEdgeOverrides(
            GradingRegion region,
            GradingZone zone,
            ZoneEdgeSettings settings,
            EdgeTreatment[] treatments,
            String[] treatmentLabels) {
        List<Vec2d> points = region.getOuterPoints();
        if (points.size() < 3) {
            return;
        }
        if (!ImGui.treeNode(PlotI18n.tr("plugin.earthwork.edge_per_edge_overrides"))) {
            return;
        }
        int edgeCount = points.size();
        for (int edgeIndex = 0; edgeIndex < edgeCount; edgeIndex++) {
            EdgeTreatment current = settings.resolveTreatment(edgeIndex);
            ImInt edgeTreatmentIndex = new ImInt(current.ordinal());
            String label = PlotI18n.tr("plugin.earthwork.edge_item", edgeIndex + 1);
            if (EarthworkUiWidgets.labeledCombo(label, "ew_edge_ovr_" + edgeIndex, edgeTreatmentIndex, treatmentLabels)) {
                int picked = edgeTreatmentIndex.get();
                if (picked >= 0 && picked < treatments.length) {
                    ctx.projectHistory().push(ctx.project());
                    setEdgeOverride(settings, edgeIndex, treatments[picked], settings.getDefaultTreatment());
                    ctx.invalidatePreview();
                }
            }
        }
        ImGui.treePop();
    }

    private static void setEdgeOverride(
            ZoneEdgeSettings settings,
            int edgeIndex,
            EdgeTreatment treatment,
            EdgeTreatment defaultTreatment) {
        List<BoundaryEdgeOverride> overrides = new ArrayList<>(settings.getEdgeOverrides());
        overrides.removeIf(item -> item != null && item.getEdgeIndex() == edgeIndex);
        if (treatment != defaultTreatment) {
            overrides.add(new BoundaryEdgeOverride(edgeIndex, treatment));
        }
        settings.setEdgeOverrides(overrides);
    }

    private void renderSelectedZoneOverlapWarnings(String zoneId) {
        if (zoneId == null || zoneId.isBlank() || ctx.project().getRegionCount() < 2) {
            return;
        }
        List<ZoneOverlapAnalyzer.ZoneOverlap> overlaps = ctx.cachedSiteOverlaps(ctx.project().getActiveSite())
            .stream()
            .filter(overlap -> overlap.involves(zoneId))
            .toList();
        if (overlaps.isEmpty()) {
            return;
        }
        ImGui.textColored(
            PluginUiColors.WARNING_OVERLAP,
            PlotI18n.tr("plugin.earthwork.zone_overlap_selected_header"));
        for (ZoneOverlapAnalyzer.ZoneOverlap overlap : overlaps) {
            String otherName = overlap.zoneIdA().equals(zoneId) ? overlap.zoneNameB() : overlap.zoneNameA();
            ImGui.bulletText(PlotI18n.tr(
                "plugin.earthwork.zone_overlap_selected_item",
                otherName,
                overlap.winnerZoneName(),
                overlap.overlapCells()));
        }
        ImGui.spacing();
    }

    private void renderBalanceScopeSettings(CompositionPolicy policy) {
        if (ctx.project().getRegionCount() < 2) {
            return;
        }
        EarthworkBalanceChoice current = EarthworkBalanceChoice.fromPolicy(policy);
        String label = current != null ? PlotI18n.tr(current.i18nKey())
            : PlotI18n.tr("plugin.earthwork.balance_choice.legacy_preserved");
        if (EarthworkUiWidgets.labeledBeginCombo(PlotI18n.tr("plugin.earthwork.balance_choice_label"), "ew_balance_choice", label)) {
            for (EarthworkBalanceChoice choice : EarthworkBalanceChoice.values()) {
                if (ImGui.selectable(PlotI18n.tr(choice.i18nKey()), choice == current) && choice != current) {
                    ctx.projectHistory().push(ctx.project());
                    choice.applyTo(policy);
                    ctx.invalidatePreview();
                }
            }
            ImGui.endCombo();
        }
        if (current == null) {
            EarthworkUiWidgets.textWrappedSafe(PlotI18n.tr("plugin.earthwork.balance_choice.legacy_hint"));
        }
    }

    private void renderOverlapResolutionSettings(CompositionPolicy policy) {
        if (ctx.project().getRegionCount() < 2) {
            return;
        }
        String[] modes = {
            CompositionPolicy.OVERLAP_HIGHEST_PRIORITY_WINS,
            CompositionPolicy.OVERLAP_LARGEST_ZONE_WINS
        };
        String[] labels = {
            PlotI18n.tr("plugin.earthwork.overlap_resolution.highest_priority_wins"),
            PlotI18n.tr("plugin.earthwork.overlap_resolution.largest_zone_wins")
        };
        int selected = CompositionPolicy.OVERLAP_LARGEST_ZONE_WINS.equals(policy.getOverlapResolution()) ? 1 : 0;
        ImInt modeIndex = new ImInt(selected);
        if (EarthworkUiWidgets.labeledCombo(PlotI18n.tr("plugin.earthwork.overlap_resolution_label"), "ew_overlap_res", modeIndex, labels)) {
            int picked = modeIndex.get();
            if (picked >= 0 && picked < modes.length) {
                ctx.projectHistory().push(ctx.project());
                policy.setOverlapResolution(modes[picked]);
                ctx.invalidatePreview();
            }
        }
        ImGui.spacing();
    }

    /**
     * 场级设置：与上方「当前分区」编辑明确分开。
     * 多区常用项（推荐方式/重叠）置顶；边界工程细节收入二级折叠。
     */
    private void renderSiteLevelSettingsSection() {
        EarthworkSite site = ctx.project().getActiveSite();
        if (site == null) {
            return;
        }
        int zoneCount = site.getZoneCount();
        boolean multiZone = zoneCount >= 2;
        boolean hasSiteExtras = !site.getExclusionZones().isEmpty()
            || !site.getBreaklines().isEmpty()
            || !site.getRetainingEdges().isEmpty();
        // 单区且无既有场级对象时，Quick 不必展开整块；建造模式仍可进排除区等
        boolean showSection = multiZone
            || hasSiteExtras
            || ctx.config().getWorkMode().showsEngineeringMetrics();
        if (!showSection) {
            return;
        }

        CompositionPolicy policy = site.getCompositionPolicy();
        if (multiZone) {
            EarthworkBalanceChoice choice = EarthworkBalanceChoice.fromPolicy(policy);
            String siteSummary = choice != null ? PlotI18n.tr(choice.i18nKey()) : null;
            sectionCard("##ew_edit_site", "site_settings", siteSummary,
                PluginSectionCard.SectionTone.LEVEL_2, false, () -> {
                EarthworkUiWidgets.textWrappedColored(
                    PluginUiColors.HINT_GRAY,
                    PlotI18n.tr("plugin.earthwork.ui.site_settings_hint"));
                renderBalanceScopeSettings(policy);
                renderOverlapResolutionSettings(policy);
            });
        }

        int extrasCount = site.getExclusionZones().size() + site.getBreaklines().size() + site.getRetainingEdges().size();
        String boundaryToolsSummary = extrasCount > 0
            ? PlotI18n.tr("plugin.earthwork.ui.summary_holes", extrasCount)
            : null;
        sectionCard("##ew_edit_site_boundary", "site_boundary_tools", boundaryToolsSummary,
            PluginSectionCard.SectionTone.NEUTRAL, false, () -> {
            renderExclusionZoneSettings(site);
            if (multiZone) {
                ImGui.spacing();
                int[] blendWidth = {policy.getBlendWidthBlocks()};
                boolean blendWidthChanged = ImGui.sliderInt(
                    PlotI18n.tr("plugin.earthwork.blend_width_blocks"),
                    blendWidth, 0, 16,
                    PlotI18n.tr("plugin.earthwork.ui.slider_blocks", blendWidth[0]));
                if (ImGui.isItemActivated()) {
                    ctx.projectHistory().push(ctx.project());
                }
                if (blendWidthChanged) {
                    policy.setBlendWidthBlocks(blendWidth[0]);
                    ctx.invalidatePreview();
                }
                UIUtils.renderEngineeringTooltip("hint.plot.earthwork.blend_width");
                ImGui.spacing();
                renderBreaklineSettings(site);
            }
            ImGui.spacing();
            renderRetainingEdgeSettings(site);
        });
    }

    private void renderBreaklineSettings(EarthworkSite site) {
        List<GradingZone> zones = new ArrayList<>(site.getGradingZones().values());
        if (zones.size() < 2) {
            return;
        }
        ImGui.text(PlotI18n.tr("plugin.earthwork.breaklines_header"));
        EarthworkUiWidgets.textWrappedColored(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr("plugin.earthwork.breaklines_hint"));
        for (Breakline breakline : site.getBreaklines()) {
            renderBreaklineRow(site, breakline, zones);
        }
        boolean narrow = EarthworkUiLayout.isNarrowPanel();
        float btnW = narrow ? ImGui.getContentRegionAvailX() : 0f;
        if (ImGui.button(PlotI18n.tr("plugin.earthwork.add_breakline"), btnW, 0)) {
            addBreakline(site, zones, defaultSiteSpanPolyline(site));
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.breakline_add");
        if (!narrow) {
            ImGui.sameLine();
        }
        if (ImGui.button(PlotI18n.tr("plugin.earthwork.breakline_from_selection"), btnW, 0)) {
            List<Vec2d> points = extractBreaklinePointsFromSelection();
            if (points.size() < 2) {
                ctx.setProjectStatus(
                    PlotI18n.tr("plugin.earthwork.polyline_no_valid_selection"),
                    EarthworkStatusLevel.WARNING);
            } else {
                addBreakline(site, zones, points);
                ctx.setProjectStatus(
                    PlotI18n.tr("plugin.earthwork.breakline_added"),
                    EarthworkStatusLevel.SUCCESS);
            }
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.breakline_from_selection");
    }

    private void addBreakline(EarthworkSite site, List<GradingZone> zones, List<Vec2d> points) {
        ctx.projectHistory().push(ctx.project());
        Breakline breakline = new Breakline(UUID.randomUUID().toString());
        breakline.setName(PlotI18n.tr("plugin.earthwork.breakline_default_name", site.getBreaklines().size() + 1));
        breakline.setPoints(points);
        breakline.setLeftZoneId(zones.get(0).getId());
        breakline.setRightZoneId(zones.get(1).getId());
        site.addBreakline(breakline);
        ctx.invalidatePreview();
    }

    /** 按场地边界跨度生成默认折线，避免固定 (5,0)–(5,10) 与真实场地无关。 */
    private static List<Vec2d> defaultSiteSpanPolyline(EarthworkSite site) {
        List<Vec2d> boundary = site.getSiteBoundary();
        if (boundary == null || boundary.size() < 2) {
            List<GradingZone> zones = new ArrayList<>(site.getGradingZones().values());
            if (!zones.isEmpty()) {
                boundary = zones.getFirst().getOuterPoints();
            }
        }
        if (boundary == null || boundary.size() < 2) {
            return List.of(new Vec2d(0, 0), new Vec2d(10, 0));
        }
        double minX = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        for (Vec2d point : boundary) {
            if (point == null) {
                continue;
            }
            minX = Math.min(minX, point.x);
            maxX = Math.max(maxX, point.x);
            minZ = Math.min(minZ, point.y);
            maxZ = Math.max(maxZ, point.y);
        }
        if (!Double.isFinite(minX) || maxX - minX < 1e-6 && maxZ - minZ < 1e-6) {
            return List.of(new Vec2d(0, 0), new Vec2d(10, 0));
        }
        double midX = (minX + maxX) * 0.5;
        double midZ = (minZ + maxZ) * 0.5;
        if (maxX - minX >= maxZ - minZ) {
            return List.of(new Vec2d(midX, minZ), new Vec2d(midX, maxZ));
        }
        return List.of(new Vec2d(minX, midZ), new Vec2d(maxX, midZ));
    }

    private void renderRetainingEdgeSettings(EarthworkSite site) {
        ImGui.text(PlotI18n.tr("plugin.earthwork.retaining_edges_header"));
        EarthworkUiWidgets.textWrappedColored(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr("plugin.earthwork.retaining_edges_hint"));
        int[] yRange = EarthworkUiWidgets.worldHeightRange();
        for (RetainingEdge edge : site.getRetainingEdges()) {
            ImGui.pushID(edge.getId());
            ImGui.text(edge.getName().isBlank() ? edge.getId() : edge.getName());
            ImGui.sameLine();
            if (ImGui.smallButton(PlotI18n.tr("plugin.earthwork.delete"))) {
                ctx.projectHistory().push(ctx.project());
                site.removeRetainingEdge(edge.getId());
                ctx.invalidatePreview();
                ImGui.popID();
                continue;
            }
            int[] topElevation = {edge.getTopElevation()};
            boolean topChanged = ImGui.sliderInt(PlotI18n.tr("plugin.earthwork.retaining_top_elevation"), topElevation, yRange[0], yRange[1], "Y=%d");
            if (ImGui.isItemActivated()) {
                ctx.projectHistory().push(ctx.project());
            }
            if (topChanged) {
                edge.setTopElevation(topElevation[0]);
                ctx.invalidatePreview();
            }
            int[] bottomElevation = {edge.getBottomElevation()};
            boolean bottomChanged = ImGui.sliderInt(PlotI18n.tr("plugin.earthwork.retaining_bottom_elevation"), bottomElevation, yRange[0], yRange[1], "Y=%d");
            if (ImGui.isItemActivated()) {
                ctx.projectHistory().push(ctx.project());
            }
            if (bottomChanged) {
                edge.setBottomElevation(bottomElevation[0]);
                ctx.invalidatePreview();
            }
            List<GradingZone> zones = new ArrayList<>(site.getGradingZones().values());
            if (!zones.isEmpty()) {
                String[] zoneLabels = zones.stream().map(GradingZone::getName).toArray(String[]::new);
                String[] zoneIds = zones.stream().map(GradingZone::getId).toArray(String[]::new);
                ImInt linkedIndex = new ImInt(indexOfZone(zoneIds, edge.getLinkedZoneId()));
                if (EarthworkUiWidgets.labeledCombo(PlotI18n.tr("plugin.earthwork.retaining_linked_zone"), "ew_ret_zone", linkedIndex, zoneLabels)) {
                    ctx.projectHistory().push(ctx.project());
                    edge.setLinkedZoneId(zoneIds[linkedIndex.get()]);
                    ctx.invalidatePreview();
                }
            }
            ImBoolean useZoneFill = new ImBoolean(edge.isUseLinkedZoneFillMaterial());
            if (ImGui.checkbox(PlotI18n.tr("plugin.earthwork.retaining_use_zone_fill_material"), useZoneFill)) {
                ctx.projectHistory().push(ctx.project());
                edge.setUseLinkedZoneFillMaterial(useZoneFill.get());
                ctx.invalidatePreview();
            }
            if (!edge.isUseLinkedZoneFillMaterial()) {
                EarthworkUiWidgets.renderWallPresets(edge.getWallMaterial(), blockId -> {
                    ctx.projectHistory().push(ctx.project());
                    edge.setWallMaterial(blockId);
                    ctx.invalidatePreview();
                });
                EarthworkUiWidgets.renderMaterialButton(ctx, PlotI18n.tr("plugin.earthwork.retaining_wall_material"), edge.getWallMaterial(),
                    blockId -> {
                        ctx.projectHistory().push(ctx.project());
                        edge.setWallMaterial(blockId);
                        ctx.invalidatePreview();
                    });
            }
            ImGui.popID();
        }
        boolean narrow = EarthworkUiLayout.isNarrowPanel();
        float btnW = narrow ? ImGui.getContentRegionAvailX() : 0f;
        if (ImGui.button(PlotI18n.tr("plugin.earthwork.add_retaining_edge"), btnW, 0)) {
            addRetainingEdge(site, defaultSiteSpanPolyline(site));
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.retaining_edge_add");
        if (!narrow) {
            ImGui.sameLine();
        }
        if (ImGui.button(PlotI18n.tr("plugin.earthwork.retaining_edge_from_selection"), btnW, 0)) {
            List<Vec2d> points = extractBreaklinePointsFromSelection();
            if (points.size() < 2) {
                ctx.setProjectStatus(
                    PlotI18n.tr("plugin.earthwork.polyline_no_valid_selection"),
                    EarthworkStatusLevel.WARNING);
            } else {
                addRetainingEdge(site, points);
                ctx.setProjectStatus(
                    PlotI18n.tr("plugin.earthwork.retaining_edge_added"),
                    EarthworkStatusLevel.SUCCESS);
            }
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.retaining_edge_from_selection");
    }

    private void addRetainingEdge(EarthworkSite site, List<Vec2d> points) {
        ctx.projectHistory().push(ctx.project());
        RetainingEdge edge = new RetainingEdge(UUID.randomUUID().toString());
        edge.setName(PlotI18n.tr("plugin.earthwork.retaining_edge_default_name", site.getRetainingEdges().size() + 1));
        edge.setPolyline(points);
        edge.setTopElevation(72);
        edge.setBottomElevation(64);
        if (!site.getGradingZones().isEmpty()) {
            edge.setLinkedZoneId(site.getGradingZones().values().iterator().next().getId());
        }
        site.addRetainingEdge(edge);
        ctx.invalidatePreview();
    }

    private void renderRegionGeometrySettings(GradingRegion region) {
        RegionGeometry geometry = region.getGeometry();
        boolean holePickingThisRegion = ctx.holePickSession().isActive()
            && ctx.holePickSession().getTargetKind() == EarthworkHolePickSession.TargetKind.REGION
            && region.getId().equals(ctx.holePickSession().getTargetId());
        if (holePickingThisRegion) {
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, PluginUiColors.STATUS_INFO);
        }
        if (ImGui.button(PlotI18n.tr(
            holePickingThisRegion
                ? "plugin.earthwork.geometry_cancel_hole_pick"
                : "plugin.earthwork.geometry_add_hole_from_selection"), 0, 0)) {
            if (holePickingThisRegion) {
                ctx.holePickSession().cancel();
                ctx.setProjectStatus(PlotI18n.tr("status.plot.earthwork.pick_hole_cancelled"));
            } else {
                startHolePick(EarthworkHolePickSession.TargetKind.REGION, region.getId());
            }
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.geometry_holes");
        if (holePickingThisRegion) {
            ImGui.popStyleColor();
        }

        if (!geometry.hasHoles()) {
            return;
        }
        List<List<Vec2d>> holes = region.getHoles();
        // 高度随孔洞条数伸缩，过多时封顶并滚动，避免固定预留空白
        float rowH = ImGui.getFrameHeightWithSpacing();
        float listH = Math.min(rowH * 6f, rowH * holes.size() + ImGui.getStyle().getItemSpacingY());
        ImGui.beginChild("earthwork_region_holes", 0, listH, true);
        WorldProjectionSnapshot holeProjection = ctx.currentProjection();
        for (int i = 0; i < holes.size(); i++) {
            ImGui.pushID("hole_" + i);
            List<Vec2d> hole = holes.get(i);
            int holeBlocks = PolygonRegionUtils.countProjectedWorldBlocks(hole, List.of(), holeProjection);
            ImGui.text(PlotI18n.tr(
                "plugin.earthwork.geometry_hole_item",
                i + 1,
                hole.size(),
                holeBlocks));
            ImGui.sameLine();
            if (ImGui.smallButton(PlotI18n.tr("plugin.earthwork.delete"))) {
                ctx.projectHistory().push(ctx.project());
                List<List<Vec2d>> updated = new ArrayList<>(holes);
                updated.remove(i);
                region.setHoles(updated);
                ctx.invalidatePreview();
                ImGui.popID();
                break;
            }
            ImGui.popID();
        }
        ImGui.endChild();
        ImGui.spacing();
    }

    private void renderExclusionZoneSettings(EarthworkSite site) {
        List<ExclusionZone> exclusions = site.getExclusionZones();
        if (exclusions.isEmpty()) {
            ImGui.textColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.earthwork.exclusions_empty"));
        } else {
            for (ExclusionZone exclusion : exclusions) {
                renderExclusionZoneRow(site, exclusion);
            }
        }
        if (ImGui.button(PlotI18n.tr("plugin.earthwork.exclusion_add_from_selection"), 0, 0)) {
            addExclusionFromSelection(site);
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.exclusion_add");
    }

    private void renderExclusionZoneRow(EarthworkSite site, ExclusionZone exclusion) {
        ImGui.pushID(exclusion.getId());
        ImGui.text(exclusion.getName().isBlank() ? exclusion.getId() : exclusion.getName());
        ImGui.sameLine();
        if (ImGui.smallButton(PlotI18n.tr("plugin.earthwork.delete"))) {
            ctx.projectHistory().push(ctx.project());
            site.removeExclusionZone(exclusion.getId());
            ctx.invalidatePreview();
            ImGui.popID();
            return;
        }

        String[] modes = {
            ExclusionZone.MODE_PRESERVE_EXISTING,
            ExclusionZone.MODE_NO_TOUCH
        };
        String[] modeLabels = {
            PlotI18n.tr("plugin.earthwork.exclusion_mode.preserve_existing"),
            PlotI18n.tr("plugin.earthwork.exclusion_mode.no_touch")
        };
        int modeIndex = ExclusionZone.MODE_NO_TOUCH.equals(exclusion.getMode()) ? 1 : 0;
        ImInt selectedMode = new ImInt(modeIndex);
        if (EarthworkUiWidgets.labeledCombo(PlotI18n.tr("plugin.earthwork.exclusion_mode_label"), "ew_excl_mode", selectedMode, modeLabels)) {
            int picked = selectedMode.get();
            if (picked >= 0 && picked < modes.length) {
                ctx.projectHistory().push(ctx.project());
                exclusion.setMode(modes[picked]);
                ctx.invalidatePreview();
            }
        }
        boolean holePickingThisExclusion = ctx.holePickSession().isActive()
            && ctx.holePickSession().getTargetKind() == EarthworkHolePickSession.TargetKind.EXCLUSION
            && exclusion.getId().equals(ctx.holePickSession().getTargetId());
        if (holePickingThisExclusion) {
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, PluginUiColors.STATUS_INFO);
        }
        if (ImGui.button(PlotI18n.tr(
            holePickingThisExclusion
                ? "plugin.earthwork.geometry_cancel_hole_pick"
                : "plugin.earthwork.geometry_add_hole_from_selection") + "##excl_hole", 0, 0)) {
            if (holePickingThisExclusion) {
                ctx.holePickSession().cancel();
                ctx.setProjectStatus(PlotI18n.tr("status.plot.earthwork.pick_hole_cancelled"));
            } else {
                startHolePick(EarthworkHolePickSession.TargetKind.EXCLUSION, exclusion.getId());
            }
        }
        if (holePickingThisExclusion) {
            ImGui.popStyleColor();
        }
        ImGui.popID();
    }

    private void startHolePick(EarthworkHolePickSession.TargetKind kind, String targetId) {
        if (kind == null || targetId == null || targetId.isBlank()) {
            return;
        }
        ctx.pickSession().cancel();
        ctx.threePointPickSession().cancel();
        com.plot.core.tool.ToolManager toolManager = ctx.host().tools();
        var selectTool = toolManager.getTool("select");
        if (!(selectTool instanceof com.plot.core.tool.BaseTool baseTool)) {
            ctx.setProjectStatus(
                PlotI18n.tr("plugin.earthwork.geometry_no_valid_selection"),
                EarthworkStatusLevel.WARNING);
            return;
        }
        toolManager.setActiveTool(selectTool);
        ctx.host().appState().setCurrentTool(baseTool);
        ctx.holePickSession().begin(kind, targetId);
        ctx.setProjectStatus(PlotI18n.tr("status.plot.earthwork.pick_hole_active"));
    }

    public void tickHolePickSession() {
        EarthworkHolePickSession.Outcome outcome = ctx.holePickSession().tick(ctx.host().appState());
        switch (outcome.getResult()) {
            case SUCCESS -> applyHolePickOutcome(outcome);
            case NEED_SELECTION -> ctx.setProjectStatus(
                PlotI18n.tr("status.plot.earthwork.pick_hole_need_selection"),
                EarthworkStatusLevel.WARNING);
            case NO_VALID -> ctx.setProjectStatus(
                PlotI18n.tr("status.plot.earthwork.pick_hole_no_valid"),
                EarthworkStatusLevel.WARNING);
            case CANCELLED -> ctx.setProjectStatus(
                PlotI18n.tr("status.plot.earthwork.pick_hole_cancelled"));
            default -> ctx.setProjectStatus(PlotI18n.tr(
                ctx.holePickSession().hintKeyForCurrentSelection(ctx.host().appState().getSelectedShapes())));
        }
    }

    private void applyHolePickOutcome(EarthworkHolePickSession.Outcome outcome) {
        if (outcome.getTargetKind() == EarthworkHolePickSession.TargetKind.EXCLUSION) {
            ExclusionZone exclusion = findExclusion(outcome.getTargetId());
            if (exclusion == null || exclusion.getGeometry().isEmpty()) {
                ctx.setProjectStatus(
                    PlotI18n.tr("plugin.earthwork.exclusion_needs_outer_ring"),
                    EarthworkStatusLevel.WARNING);
                return;
            }
            addHoleFromShapes(exclusion.getGeometry(), outcome.getShapes(), hole -> {
                List<List<Vec2d>> holes = new ArrayList<>(exclusion.getHoles());
                holes.add(hole);
                exclusion.setHoles(holes);
            });
            return;
        }

        GradingRegion region = ctx.project().getRegion(outcome.getTargetId());
        if (region == null) {
            ctx.setProjectStatus(
                PlotI18n.tr("plugin.earthwork.geometry_no_valid_selection"),
                EarthworkStatusLevel.WARNING);
            return;
        }
        addHoleFromShapes(region.getGeometry(), outcome.getShapes(), hole -> {
            List<List<Vec2d>> holes = new ArrayList<>(region.getHoles());
            holes.add(hole);
            region.setHoles(holes);
        });
    }

    private ExclusionZone findExclusion(String exclusionId) {
        EarthworkSite site = ctx.project().getActiveSite();
        if (site == null || exclusionId == null) {
            return null;
        }
        for (ExclusionZone exclusion : site.getExclusionZones()) {
            if (exclusionId.equals(exclusion.getId())) {
                return exclusion;
            }
        }
        return null;
    }

    private void addHoleFromShapes(
            RegionGeometry geometry,
            List<Shape> shapes,
            java.util.function.Consumer<List<Vec2d>> applier) {
        List<Vec2d> hole = EarthworkGeometryUtils.findBestHoleFromSelection(
            shapes, geometry.outerRing(), geometry.holes());
        if (hole.size() < 3) {
            EarthworkGeometryUtils.HoleAddIssue issue = EarthworkGeometryUtils.diagnoseHoleSelection(
                shapes, geometry.outerRing(), geometry.holes());
            ctx.setProjectStatus(PlotI18n.tr(issue.statusKey()), EarthworkStatusLevel.WARNING);
            return;
        }
        ctx.projectHistory().push(ctx.project());
        applier.accept(hole);
        ctx.invalidatePreview();
        ctx.setProjectStatus(
            PlotI18n.tr("plugin.earthwork.geometry_hole_added"),
            EarthworkStatusLevel.SUCCESS);
    }

    private void addExclusionFromSelection(EarthworkSite site) {
        List<Vec2d> outer = extractRegionOutlineFromSelection();
        if (outer.size() < 3) {
            ctx.setProjectStatus(
                PlotI18n.tr("plugin.earthwork.geometry_no_valid_selection"),
                EarthworkStatusLevel.WARNING);
            return;
        }
        ctx.projectHistory().push(ctx.project());
        ExclusionZone exclusion = new ExclusionZone(UUID.randomUUID().toString(), outer);
        exclusion.setName(PlotI18n.tr(
            "plugin.earthwork.exclusion_default_name",
            site.getExclusionZones().size() + 1));
        site.addExclusionZone(exclusion);
        ctx.invalidatePreview();
        ctx.setProjectStatus(
            PlotI18n.tr("plugin.earthwork.exclusion_added"),
            EarthworkStatusLevel.SUCCESS);
    }

    private List<Vec2d> extractRegionOutlineFromSelection() {
        for (Shape shape : ctx.host().appState().getSelectedShapes()) {
            List<Vec2d> points = EarthworkGeometryUtils.extractRegionPoints(shape);
            if (points.size() >= 3) {
                return points;
            }
        }
        return List.of();
    }

    private List<Vec2d> extractBreaklinePointsFromSelection() {
        List<Vec2d> points = new ArrayList<>();
        for (Shape shape : ctx.host().appState().getSelectedShapes()) {
            if (shape instanceof LineShape || shape instanceof PolylineShape || shape instanceof FreeDrawPath) {
                List<Vec2d> shapePoints = shape.getPoints();
                if (shapePoints != null && shapePoints.size() >= 2) {
                    for (Vec2d point : shapePoints) {
                        if (point != null) {
                            points.add(new Vec2d(point.x, point.y));
                        }
                    }
                    return points;
                }
            }
        }
        return points;
    }

    private void renderRoadCorridorSettings(GradingZone zone) {
        List<RoadEarthworkSurfaceSampler.EdgeRef> edges = EarthworkUiLookups.listAvailableRoadEdges();
        if (edges.isEmpty()) {
            ImGui.textColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.earthwork.no_road_edges_available"));
            return;
        }
        String[] labels = edges.stream().map(RoadEarthworkSurfaceSampler.EdgeRef::label).toArray(String[]::new);
        String[] ids = edges.stream().map(RoadEarthworkSurfaceSampler.EdgeRef::id).toArray(String[]::new);
        int currentIndex = indexOfZone(ids, zone.getRoadEdgeRef());
        ImInt edgeIndex = new ImInt(currentIndex);
        if (EarthworkUiWidgets.labeledCombo(PlotI18n.tr("plugin.earthwork.road_edge_ref"), "ew_road_edge", edgeIndex, labels)) {
            int picked = edgeIndex.get();
            if (picked >= 0 && picked < ids.length) {
                ctx.projectHistory().push(ctx.project());
                zone.setRoadEdgeRef(ids[picked]);
                ctx.invalidatePreview();
            }
        }
        String roadEdgeRef = zone.getRoadEdgeRef();
        if (!roadEdgeRef.isBlank()) {
            com.plot.api.plugin.IPlugin plugin = PluginManager.getInstance().getPlugin("road_system");
            if (plugin instanceof RoadSystemPlugin roadPlugin
                    && !roadPlugin.hasEarthworkDesignElevation(roadEdgeRef)) {
                EarthworkUiWidgets.textWrappedColored(
                    PluginUiColors.HINT_GRAY,
                    PlotI18n.tr("plugin.earthwork.no_road_design_elevation"));
            }
        }
        if (zone.getDesignSurface().hasBakedElevation()) {
            ImGui.text(PlotI18n.tr(
                "plugin.earthwork.baked_samples",
                zone.getDesignSurface().getBakedElevationGrid().sampleCount()));
        }
        int[] corridorMargin = {zone.getDesignSurface().getWorkingMarginBlocks()};
        boolean corridorMarginChanged = ImGui.sliderInt(
            PlotI18n.tr("plugin.earthwork.corridor_margin_blocks"),
            corridorMargin, 0, 8,
            PlotI18n.tr("plugin.earthwork.ui.slider_blocks", corridorMargin[0]));
        if (ImGui.isItemActivated()) {
            ctx.projectHistory().push(ctx.project());
        }
        if (corridorMarginChanged) {
            zone.getDesignSurface().setWorkingMarginBlocks(corridorMargin[0]);
            ctx.invalidatePreview();
        }
        boolean narrow = EarthworkUiLayout.isNarrowPanel();
        float btnW = narrow ? ImGui.getContentRegionAvailX() : 0f;
        if (ImGui.button(PlotI18n.tr("plugin.earthwork.import_corridor_outline"), btnW, 0)) {
            importRoadCorridorOutline(zone);
        }
        if (!narrow) {
            ImGui.sameLine();
        }
        if (ImGui.button(PlotI18n.tr("plugin.earthwork.bake_road_elevations"), btnW, 0)) {
            bakeRoadCorridorElevations(zone);
        }
        if (!narrow) {
            ImGui.sameLine();
        }
        if (ImGui.button(PlotI18n.tr("plugin.earthwork.import_road_centerline_breakline"), btnW, 0)) {
            importRoadCenterlineBreakline(zone);
        }
    }

    private void importRoadCorridorOutline(GradingZone zone) {
        if (zone == null || zone.getRoadEdgeRef().isBlank()) {
            return;
        }
        com.plot.api.plugin.IPlugin plugin = PluginManager.getInstance().getPlugin("road_system");
        if (!(plugin instanceof RoadSystemPlugin roadPlugin)) {
            return;
        }
        RegionGeometry region = roadPlugin.resolveEarthworkCorridorRegion(
            zone.getRoadEdgeRef(),
            zone.getDesignSurface().getWorkingMarginBlocks());
        if (!replaceRoadCorridorGeometry(zone, region, ctx.project(), ctx.projectHistory())) {
            ctx.setProjectStatus(PlotI18n.tr("plugin.earthwork.import_corridor_failed"));
            return;
        }
        ctx.setProjectStatus(PlotI18n.tr("plugin.earthwork.import_corridor_success"));
        ctx.invalidatePreview();
    }

    static boolean replaceRoadCorridorGeometry(
            GradingZone zone, RegionGeometry region, EarthworkProject project, EarthworkProjectHistory history) {
        if (region == null || region.isEmpty()) {
            return false;
        }
        history.push(project);
        zone.setGeometry(region);
        return true;
    }

    private void importRoadCenterlineBreakline(GradingZone zone) {
        if (zone == null || zone.getRoadEdgeRef().isBlank()) {
            return;
        }
        EarthworkSite site = ctx.project().getActiveSite();
        List<GradingZone> zones = new ArrayList<>(site.getGradingZones().values());
        if (zones.size() < 2) {
            ctx.setProjectStatus(PlotI18n.tr("plugin.earthwork.breaklines_need_two_zones"));
            return;
        }
        com.plot.api.plugin.IPlugin plugin = PluginManager.getInstance().getPlugin("road_system");
        if (!(plugin instanceof RoadSystemPlugin roadPlugin)) {
            return;
        }
        List<Vec2d> centerline = roadPlugin.resolveEarthworkRoadCenterline(zone.getRoadEdgeRef());
        if (centerline.size() < 2) {
            ctx.setProjectStatus(PlotI18n.tr("plugin.earthwork.import_corridor_failed"));
            return;
        }
        ctx.projectHistory().push(ctx.project());
        Breakline breakline = new Breakline(UUID.randomUUID().toString());
        breakline.setName(PlotI18n.tr("plugin.earthwork.road_centerline_breakline_name", zone.getName()));
        breakline.setPoints(centerline);
        breakline.setRole(Breakline.ROLE_NO_BLENDING);
        breakline.setLeftZoneId(zones.get(0).getId());
        breakline.setRightZoneId(zones.get(1).getId());
        site.addBreakline(breakline);
        ctx.setProjectStatus(PlotI18n.tr("plugin.earthwork.import_road_centerline_success"));
        ctx.invalidatePreview();
    }

    private void bakeRoadCorridorElevations(GradingZone zone) {
        if (zone == null || zone.getRoadEdgeRef().isBlank()) {
            return;
        }
        World world = EarthworkUiWidgets.getClientWorld();
        if (world == null) {
            ctx.setProjectStatus(PlotI18n.tr("plugin.earthwork.generate_world_unavailable"));
            return;
        }
        ctx.projectHistory().push(ctx.project());
        EarthworkSite site = ctx.project().getActiveSite();
        TerrainSnapshot terrain = ctx.terrainSnapshotCache().captureFreshSite(site, world, ctx.host().coordinates());
        int bakedCount = RoadCorridorBaker.bake(zone, terrain, EarthworkUiLookups.createRoadSurfaceLookup());
        if (bakedCount <= 0) {
            com.plot.api.plugin.IPlugin plugin = PluginManager.getInstance().getPlugin("road_system");
            if (plugin instanceof RoadSystemPlugin roadPlugin
                    && !roadPlugin.hasEarthworkDesignElevation(zone.getRoadEdgeRef())) {
                ctx.setProjectStatus(PlotI18n.tr("plugin.earthwork.no_road_design_elevation"));
            } else {
                ctx.setProjectStatus(PlotI18n.tr("plugin.earthwork.bake_road_failed"));
            }
        } else {
            ctx.setProjectStatus(PlotI18n.tr("plugin.earthwork.bake_road_success", bakedCount));
        }
        ctx.invalidatePreview();
    }

    private void renderBreaklineRow(EarthworkSite site, Breakline breakline, List<GradingZone> zones) {
        ImGui.pushID(breakline.getId());
        ImGui.text(breakline.getName());
        ImGui.sameLine();
        if (ImGui.smallButton(PlotI18n.tr("plugin.earthwork.delete"))) {
            ctx.projectHistory().push(ctx.project());
            site.removeBreakline(breakline.getId());
            ctx.invalidatePreview();
            ImGui.popID();
            return;
        }

        String[] zoneLabels = zones.stream().map(GradingZone::getName).toArray(String[]::new);
        String[] zoneIds = zones.stream().map(GradingZone::getId).toArray(String[]::new);

        ImInt leftIndex = new ImInt(indexOfZone(zoneIds, breakline.getLeftZoneId()));
        if (EarthworkUiWidgets.labeledCombo(PlotI18n.tr("plugin.earthwork.breakline_left_zone"), "ew_bl_left", leftIndex, zoneLabels)) {
            ctx.projectHistory().push(ctx.project());
            breakline.setLeftZoneId(zoneIds[leftIndex.get()]);
            ctx.invalidatePreview();
        }
        ImInt rightIndex = new ImInt(indexOfZone(zoneIds, breakline.getRightZoneId()));
        if (EarthworkUiWidgets.labeledCombo(PlotI18n.tr("plugin.earthwork.breakline_right_zone"), "ew_bl_right", rightIndex, zoneLabels)) {
            ctx.projectHistory().push(ctx.project());
            breakline.setRightZoneId(zoneIds[rightIndex.get()]);
            ctx.invalidatePreview();
        }
        ImGui.popID();
    }

    private static int indexOfZone(String[] zoneIds, String zoneId) {
        for (int i = 0; i < zoneIds.length; i++) {
            if (zoneIds[i].equals(zoneId)) {
                return i;
            }
        }
        return 0;
    }

    private void renderBuildingLinkSelector(GradingZone zone, boolean setSourceOnImport) {
        List<BuildingFootprint> buildings = EarthworkUiLookups.listAvailableBuildings();
        if (buildings.isEmpty()) {
            EarthworkUiWidgets.textWrappedColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.earthwork.no_buildings_available"));
            return;
        }
        String[] labels = buildings.stream().map(BuildingFootprint::getName).toArray(String[]::new);
        String[] ids = buildings.stream().map(BuildingFootprint::getId).toArray(String[]::new);
        int currentIndex = indexOfZone(ids, zone.getBuildingFootprintRef());
        ImInt buildingIndex = new ImInt(currentIndex);
        if (EarthworkUiWidgets.labeledCombo(PlotI18n.tr("plugin.earthwork.building_footprint_ref"), "ew_bldg_ref", buildingIndex, labels)) {
            int picked = buildingIndex.get();
            if (picked >= 0 && picked < ids.length) {
                ctx.projectHistory().push(ctx.project());
                zone.setBuildingFootprintRef(ids[picked]);
                zone.getDesignSurface().setElevationSource(DesignSurfaceElevationSource.BUILDING_BASE_ELEVATION);
                ctx.invalidatePreview();
            }
        }
        if (ImGui.button(PlotI18n.tr("plugin.earthwork.import_building_outline"), 0, 0)) {
            BuildingFootprint footprint = buildings.get(buildingIndex.get());
            if (footprint != null) {
                ctx.projectHistory().push(ctx.project());
                zone.setOuterPoints(footprint.getOuterPoints());
                zone.setBuildingFootprintRef(footprint.getId());
                if (setSourceOnImport) {
                    zone.getDesignSurface().setElevationSource(DesignSurfaceElevationSource.BUILDING_BASE_ELEVATION);
                }
                ctx.invalidatePreview();
            }
        }
    }

    private void renderBuildingPadSettings(GradingZone zone) {
        renderBuildingLinkSelector(zone, false);

        boolean useBuildingElevation = zone.getDesignSurface().getElevationSource()
            == DesignSurfaceElevationSource.BUILDING_BASE_ELEVATION;
        ImBoolean useBuildingRef = new ImBoolean(useBuildingElevation);
        if (ImGui.checkbox(PlotI18n.tr("plugin.earthwork.use_building_base_elevation"), useBuildingRef)) {
            ctx.projectHistory().push(ctx.project());
            zone.getDesignSurface().setElevationSource(useBuildingRef.get()
                ? DesignSurfaceElevationSource.BUILDING_BASE_ELEVATION
                : DesignSurfaceElevationSource.MANUAL);
            ctx.invalidatePreview();
        }

        if (!useBuildingRef.get()) {
            int[] yRange = EarthworkUiWidgets.worldHeightRange();
            Integer manual = zone.getDesignSurface().getElevation();
            int initial = manual != null ? manual : 64;
            int[] elevation = {initial};
            boolean padElevChanged = ImGui.sliderInt(PlotI18n.tr("plugin.earthwork.pad_elevation"), elevation, yRange[0], yRange[1], "Y=%d");
            if (ImGui.isItemActivated()) {
                ctx.projectHistory().push(ctx.project());
            }
            if (padElevChanged) {
                zone.getDesignSurface().setElevation(elevation[0]);
                ctx.invalidatePreview();
            }
        }
        renderBuildingPadElevationSyncHints(zone);
    }

    private void renderBuildingPadElevationSyncHints(GradingZone zone) {
        String ref = zone.getBuildingFootprintRef();
        if (ref == null || ref.isBlank()) {
            return;
        }
        BuildingFootprint footprint = EarthworkUiLookups.createBuildingFootprintLookup().getFootprint(ref);
        boolean useBuildingElevation = zone.getDesignSurface().getElevationSource()
            == DesignSurfaceElevationSource.BUILDING_BASE_ELEVATION;

        if (useBuildingElevation) {
            Integer manual = footprint != null ? footprint.getManualBaseElevation() : null;
            if (manual != null) {
                EarthworkUiWidgets.textWrappedColored(PluginUiColors.HINT_GRAY, PlotI18n.tr(
                    "plugin.earthwork.pad_follows_building_manual", manual));
            } else {
                EarthworkUiWidgets.textWrappedColored(PluginUiColors.HINT_GRAY,
                    PlotI18n.tr("plugin.earthwork.pad_follows_building_terrain"));
            }
            return;
        }

        Integer padElevation = zone.getDesignSurface().getElevation();
        if (padElevation != null) {
            EarthworkUiWidgets.textWrappedColored(PluginUiColors.HINT_GRAY, PlotI18n.tr(
                "plugin.earthwork.pad_drives_building", padElevation));
        } else {
            EarthworkUiWidgets.textWrappedColored(PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.earthwork.pad_drives_building_preview"));
        }
        if (footprint != null && footprint.getManualBaseElevation() != null) {
            EarthworkUiWidgets.textWrappedColored(PluginUiColors.WARNING,
                PlotI18n.tr("plugin.earthwork.building_manual_overrides_pad"));
        }
    }

    private void renderExcavationPitSettings(GradingZone zone) {
        renderBuildingLinkSelector(zone, true);

        boolean useBuildingBottom = zone.getDesignSurface().getElevationSource()
            == DesignSurfaceElevationSource.BUILDING_BASE_ELEVATION;
        ImBoolean useBuildingRef = new ImBoolean(useBuildingBottom);
        if (ImGui.checkbox(PlotI18n.tr("plugin.earthwork.use_building_pit_bottom"), useBuildingRef)) {
            ctx.projectHistory().push(ctx.project());
            zone.getDesignSurface().setElevationSource(useBuildingRef.get()
                ? DesignSurfaceElevationSource.BUILDING_BASE_ELEVATION
                : DesignSurfaceElevationSource.MANUAL);
            ctx.invalidatePreview();
        }

        if (useBuildingRef.get()) {
            DesignSurface surface = zone.getDesignSurface();
            int[] digDown = {surface.getDigDownBlocks()};
            boolean digDownChanged = ImGui.sliderInt(
                PlotI18n.tr("plugin.earthwork.dig_down_blocks"), digDown, 0, 192,
                PlotI18n.tr("plugin.earthwork.ui.slider_blocks", digDown[0]));
            if (ImGui.isItemActivated()) {
                ctx.projectHistory().push(ctx.project());
            }
            if (digDownChanged) {
                surface.setDigDownBlocks(digDown[0]);
                ctx.invalidatePreview();
            }
            EarthworkUiWidgets.textWrappedSafe(PlotI18n.tr("plugin.earthwork.dig_down_hint", surface.getDigDownBlocks()));
        } else {
            int[] yRange = EarthworkUiWidgets.worldHeightRange();
            Integer bottom = zone.getDesignSurface().getBottomElevation();
            int[] bottomElevation = {bottom != null ? bottom : 60};
            boolean pitBottomChanged = ImGui.sliderInt(PlotI18n.tr("plugin.earthwork.pit_bottom_elevation"), bottomElevation, yRange[0], yRange[1], "Y=%d");
            if (ImGui.isItemActivated()) {
                ctx.projectHistory().push(ctx.project());
            }
            if (pitBottomChanged) {
                zone.getDesignSurface().setBottomElevation(bottomElevation[0]);
                ctx.invalidatePreview();
            }
        }

        if (ctx.config().getWorkMode().showsEngineeringMetrics()) {
            int[] workingMargin = {zone.getDesignSurface().getWorkingMarginBlocks()};
            boolean workingMarginChanged = ImGui.sliderInt(
                PlotI18n.tr("plugin.earthwork.pit_expansion"), workingMargin, 0, 8,
                PlotI18n.tr("plugin.earthwork.ui.slider_blocks", workingMargin[0]));
            if (ImGui.isItemActivated()) {
                ctx.projectHistory().push(ctx.project());
            }
            if (workingMarginChanged) {
                zone.getDesignSurface().setWorkingMarginBlocks(workingMargin[0]);
                ctx.invalidatePreview();
            }
        }

        int[] slopePitch = {zone.getDesignSurface().getSlopePitchRatio()};
        boolean pitPitchChanged = ImGui.sliderInt(PlotI18n.tr("plugin.earthwork.pit_slope_pitch"), slopePitch, 1, 16, "%d:1");
        if (ImGui.isItemActivated()) {
            ctx.projectHistory().push(ctx.project());
        }
        if (pitPitchChanged) {
            zone.getDesignSurface().setSlopePitchRatio(slopePitch[0]);
            ctx.invalidatePreview();
        }
    }

    private void renderFlatSurfaceSettings(GradingRegion region) {
        ctx.autoBalanceRef().set(region.isAutoBalance());
        if (ImGui.checkbox(PlotI18n.tr("plugin.earthwork.auto_balance"), ctx.autoBalanceRef())) {
            ctx.projectHistory().push(ctx.project());
            region.setAutoBalance(ctx.autoBalanceRef().get());
            GradingZone zone = ctx.project().getZone(region.getId());
            if (zone != null) {
                zone.syncVerticalPolicyWithAutoBalance();
            }
            ctx.invalidatePreview();
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.auto_balance");

        if (!region.isAutoBalance()) {
            int[] yRange = EarthworkUiWidgets.worldHeightRange();
            Integer current = region.getManualTargetElevation();
            if (!region.getId().equals(flatHeightInputRegion)
                || (!java.util.Objects.equals(current, flatDisplayedHeight) && !ImGui.isAnyItemActive())) {
                flatHeightInput.set(current != null ? current.toString() : "");
                flatHeightInputRegion = region.getId();
                flatDisplayedHeight = current;
            }
            ImGui.textUnformatted(PlotI18n.tr("plugin.earthwork.target_elevation"));
            ImGui.setNextItemWidth(HEIGHT_INPUT_WIDTH);
            boolean inputChanged = ImGui.inputText("##edit_flat_target_input", flatHeightInput);
            if (ImGui.isItemActivated()) {
                ctx.projectHistory().push(ctx.project());
            }
            if (inputChanged) {
                Integer parsed = EarthworkUiPresentation.parseHeight(flatHeightInput.get(), yRange[0], yRange[1]);
                region.setManualTargetElevation(parsed);
                flatDisplayedHeight = parsed;
                ctx.invalidatePreview();
            }
            current = region.getManualTargetElevation();
            if (current == null) {
                EarthworkUiWidgets.textWrappedColored(PluginUiColors.WARNING,
                    PlotI18n.tr("plugin.earthwork.ui.height_required", yRange[0], yRange[1]));
                return;
            }
            ImGui.sameLine();
            ImGui.setNextItemWidth(Math.max(1f, ImGui.getContentRegionAvailX()));
            int[] elevation = {current};
            boolean elevationChanged = ImGui.sliderInt(
                "##edit_flat_target_y",
                elevation, yRange[0], yRange[1], "Y=%d");
            if (ImGui.isItemActivated()) {
                ctx.projectHistory().push(ctx.project());
            }
            if (elevationChanged && elevation[0] != current) {
                region.setManualTargetElevation(elevation[0]);
                flatHeightInput.set(Integer.toString(elevation[0]));
                flatDisplayedHeight = elevation[0];
                ctx.invalidatePreview();
            }
        }
    }

    private void renderFixedSlopeSettings(GradingRegion region) {
        float[] direction = {(float) region.getSlopeDirectionDegrees()};
        boolean directionChanged = ImGui.sliderFloat(
            PlotI18n.tr("plugin.earthwork.slope_direction"),
            direction, 0.0f, 359.0f, "%.0f°");
        if (ImGui.isItemActivated()) {
            ctx.projectHistory().push(ctx.project());
        }
        if (directionChanged) {
            region.setSlopeDirectionDegrees(direction[0]);
            ctx.invalidatePreview();
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.slope_direction");

        int[] pitch = {region.getSlopePitchRatio()};
        boolean pitchChanged = ImGui.sliderInt(
            PlotI18n.tr("plugin.earthwork.slope_pitch"),
            pitch, 1, 32, "%d:1");
        if (ImGui.isItemActivated()) {
            ctx.projectHistory().push(ctx.project());
        }
        if (pitchChanged) {
            region.setSlopePitchRatio(pitch[0]);
            ctx.invalidatePreview();
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.slope_pitch");

        int[] yRange = EarthworkUiWidgets.worldHeightRange();
        int anchorInitial = region.getSlopeAnchorElevation() != null ? region.getSlopeAnchorElevation() : 64;
        int[] anchorElevation = {anchorInitial};
        boolean anchorChanged = ImGui.sliderInt(
            PlotI18n.tr("plugin.earthwork.slope_anchor_elevation"),
            anchorElevation, yRange[0], yRange[1], "Y=%d");
        if (ImGui.isItemActivated()) {
            ctx.projectHistory().push(ctx.project());
        }
        if (anchorChanged) {
            region.setSlopeAnchorElevation(anchorElevation[0]);
            ctx.invalidatePreview();
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.slope_anchor_elevation");

        if (ImGui.button(PlotI18n.tr("plugin.earthwork.slope_reset_anchor"))) {
            ctx.projectHistory().push(ctx.project());
            region.setSlopeAnchorCanvas(EarthworkGeometryUtils.computeCentroid(region.getOuterPoints()));
            initializeSurfaceDefaults(region, GradingSurfaceMode.SINGLE_SLOPE_PLANE);
            ctx.invalidatePreview();
        }
    }

    private void renderThreePointSurfaceSettings(GradingRegion region) {
        if (ImGui.button(PlotI18n.tr("plugin.earthwork.three_point_reset"))) {
            ctx.projectHistory().push(ctx.project());
            initializeSurfaceDefaults(region, GradingSurfaceMode.THREE_POINT_PLANE);
            ctx.invalidatePreview();
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.three_point_reset");

        int[] yRange = EarthworkUiWidgets.worldHeightRange();
        var bounds = EarthworkGeometryUtils.computeBounds(region.getOuterPoints());
        for (int i = 0; i < 3; i++) {
            ImGui.separator();
            ImGui.text(PlotI18n.tr("plugin.earthwork.three_point_label", i + 1));

            float[] canvasX = {(float) region.getThreePointCanvasX(i)};
            boolean xChanged = ImGui.sliderFloat(
                PlotI18n.tr("plugin.earthwork.three_point_canvas_x") + "##tp_x_" + i,
                canvasX,
                (float) bounds.minX(), (float) bounds.maxX(),
                "%.1f");
            if (ImGui.isItemActivated()) {
                ctx.projectHistory().push(ctx.project());
            }
            if (xChanged) {
                region.setThreePointCanvasX(i, canvasX[0]);
                ctx.invalidatePreview();
            }

            float[] canvasZ = {(float) region.getThreePointCanvasY(i)};
            boolean zChanged = ImGui.sliderFloat(
                PlotI18n.tr("plugin.earthwork.three_point_canvas_z") + "##tp_z_" + i,
                canvasZ,
                (float) bounds.minZ(), (float) bounds.maxZ(),
                "%.1f");
            if (ImGui.isItemActivated()) {
                ctx.projectHistory().push(ctx.project());
            }
            if (zChanged) {
                region.setThreePointCanvasY(i, canvasZ[0]);
                ctx.invalidatePreview();
            }

            int[] elevation = {region.getThreePointElevation(i)};
            boolean yChanged = ImGui.sliderInt(
                PlotI18n.tr("plugin.earthwork.three_point_elevation") + "##tp_y_" + i,
                elevation, yRange[0], yRange[1], "Y=%d");
            if (ImGui.isItemActivated()) {
                ctx.projectHistory().push(ctx.project());
            }
            if (yChanged) {
                region.setThreePointElevation(i, elevation[0]);
                ctx.invalidatePreview();
            }

            boolean pickingThisPoint = ctx.threePointPickSession().isActive()
                && ctx.threePointPickSession().getControlPointIndex() == i;
            if (pickingThisPoint) {
                ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, PluginUiColors.STATUS_INFO);
            }
            String pickLabel = PlotI18n.tr(pickingThisPoint
                ? "plugin.earthwork.ui.three_point_cancel_pick"
                : "plugin.earthwork.three_point_pick");
            if (ImGui.button(pickLabel + "##pick_" + i)) {
                if (pickingThisPoint) {
                    ctx.threePointPickSession().cancel();
                    ctx.setProjectStatus(PlotI18n.tr("status.plot.earthwork.three_point_pick_cancelled"));
                } else {
                    startThreePointPick(region, i);
                }
            }
            if (pickingThisPoint) {
                ImGui.popStyleColor();
            }
            UIUtils.renderEngineeringTooltip("hint.plot.earthwork.three_point_pick");
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.three_point");
    }

    private void renderFitSlopeSettings(GradingRegion region) {
        ImBoolean balanceRef = new ImBoolean(region.isFitSlopeBalanceCutFill());
        if (ImGui.checkbox(PlotI18n.tr("plugin.earthwork.fit_slope_balance"), balanceRef)) {
            ctx.projectHistory().push(ctx.project());
            region.setFitSlopeBalanceCutFill(balanceRef.get());
            ctx.invalidatePreview();
        }
        UIUtils.renderEngineeringTooltip("hint.plot.earthwork.fit_slope_balance");
        EarthworkUiWidgets.textWrappedColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.earthwork.fit_slope_hint"));
    }

    private void initializeSurfaceDefaults(GradingRegion region, GradingSurfaceMode mode) {
        com.plot.api.world.ICoordinateService transformer = ctx.host().coordinates();
        World world = EarthworkUiWidgets.getClientWorld();
        if (world == null) {
            return;
        }
        TerrainSnapshot terrain = ctx.terrainSnapshotCache().getOrCapture(region, world, transformer);
        if (terrain.isEmpty()) {
            return;
        }

        if (mode == GradingSurfaceMode.THREE_POINT_PLANE) {
            GradingSurfaceResolver.initializeThreePointDefaults(
                region, terrain.centers(), terrain.groundHeights(), transformer);
        } else if (mode == GradingSurfaceMode.SINGLE_SLOPE_PLANE) {
            GradingSurfaceResolver.initializeFixedSlopeDefaults(
                region, terrain.centers(), terrain.groundHeights(), transformer);
        }
    }

    private void startThreePointPick(GradingRegion region, int controlPointIndex) {
        if (region == null || controlPointIndex < 0 || controlPointIndex > 2) {
            return;
        }
        if (EarthworkUiWidgets.getClientWorld() == null) {
            ctx.setProjectStatus(PlotI18n.tr("status.plot.earthwork.three_point_pick_world_unavailable"));
            return;
        }
        ctx.pickSession().cancel();
        ctx.holePickSession().cancel();
        ctx.threePointPickSession().begin(controlPointIndex);
        ctx.setProjectStatus(PlotI18n.tr("status.plot.earthwork.three_point_pick_active", controlPointIndex + 1));
    }

    public void tickThreePointPickSession() {
        GradingRegion region = ctx.project().getRegion(ctx.selectedRegionId());
        if (region == null) {
            ctx.threePointPickSession().cancel();
            return;
        }

        EarthworkThreePointPickSession.Outcome outcome =
            ctx.threePointPickSession().tick(ctx.host().appState(), region.getOuterPoints(), ctx.host().coordinates());
        switch (outcome.getResult()) {
            case PICKED -> {
                EarthworkThreePointPickSession.PickResult pick = outcome.getPick();
                if (pick != null) {
                    ctx.projectHistory().push(ctx.project());
                    region.setThreePointControl(
                        outcome.getControlPointIndex(),
                        pick.canvasPoint(),
                        pick.elevation());
                    ctx.invalidatePreview();
                    ctx.setProjectStatus(PlotI18n.tr(
                        "status.plot.earthwork.three_point_pick_success",
                        outcome.getControlPointIndex() + 1));
                }
            }
            case OUTSIDE_REGION -> ctx.setProjectStatus(
                PlotI18n.tr("status.plot.earthwork.three_point_pick_outside_region"));
            case WORLD_UNAVAILABLE -> ctx.setProjectStatus(
                PlotI18n.tr("status.plot.earthwork.three_point_pick_world_unavailable"));
            case CANCELLED -> ctx.setProjectStatus(
                PlotI18n.tr("status.plot.earthwork.three_point_pick_cancelled"));
            default -> {
                int activeIndex = ctx.threePointPickSession().getControlPointIndex();
                if (activeIndex >= 0) {
                    ctx.setProjectStatus(PlotI18n.tr(
                        "status.plot.earthwork.three_point_pick_active",
                        activeIndex + 1));
                }
            }
        }
    }
}
