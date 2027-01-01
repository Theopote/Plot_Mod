package com.plot.plugin.building.ui;

import com.plot.plugin.building.BuildingListHelper;
import com.plot.plugin.building.generation.BuildingCanvasScale;
import com.plot.plugin.building.model.BuildingFootprint;
import com.plot.plugin.building.model.BuildingFootprint.RoofType;
import com.plot.plugin.building.preset.BuildingPreset;
import com.plot.plugin.building.preset.BuildingPresetCatalog;
import com.plot.plugin.building.site.BuildingSiteElevationResolver;
import com.plot.plugin.ui.PluginSectionCard;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.component.UIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.flag.ImGuiTreeNodeFlags;
import imgui.type.ImBoolean;
import imgui.type.ImInt;

import java.util.List;

/** 建筑编辑 Tab：单体/批量参数与预设。 */
public final class BuildingEditPanel {
    private final BuildingUiContext ctx;
    private final BuildingPresetBrowserPanel presetBrowserPanel;
    private final BuildingOrbitPreviewRenderer editOrbitPreview = new BuildingOrbitPreviewRenderer();
    private int canvasScaleFrame = -1;
    private String canvasScaleBuildingId = "";
    private BuildingCanvasScale cachedCanvasScale;

    public BuildingEditPanel(BuildingUiContext ctx, BuildingPresetBrowserPanel presetBrowserPanel) {
        this.ctx = ctx;
        this.presetBrowserPanel = presetBrowserPanel;
    }

    public void render() {
        ctx.selection().retainExisting(ctx.project());
        if (ctx.project().getBuildingCount() == 0) {
            BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.building.select_building_hint"));
            return;
        }
        int selectedCount = ctx.selection().size();
        if (selectedCount > 1) {
            renderBatchMode();
            return;
        }
        BuildingFootprint building = ctx.selection().primary(ctx.project());
        if (building == null) {
            List<BuildingFootprint> buildings = BuildingListHelper.sorted(
                ctx.project(),
                ctx.buildingSortMode(),
                ctx.currentProjection(),
                ctx.blockCountCache());
            if (buildings.isEmpty()) {
                return;
            }
            building = buildings.getFirst();
            ctx.selection().select(building.getId(), false);
        }
        renderSingleMode();
    }

    private void renderBatchMode() {
        BuildingUiWidgets.beginFormPanel();
        ImGui.textUnformatted(PlotI18n.tr("plugin.building.edit_batch_title", ctx.selection().size()));
        BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.building.edit_batch_hint"));
        String batchBtn = presetBrowserPanel.isOpen()
            ? PlotI18n.tr("plugin.building.browser.close_button")
            : PlotI18n.tr("plugin.building.browser.open_batch_button", ctx.selection().size());
        if (ImGui.button(batchBtn + "##open_building_batch_browser", ImGui.getContentRegionAvailX(), 0f)) {
            List<BuildingFootprint> targets = ctx.selection().resolve(ctx.project());
            presetBrowserPanel.toggle(BuildingPresetBrowserPanel.resolveSharedPresetId(targets));
        }
        renderInlinePreviewRefresh(ctx.selection().resolve(ctx.project()));
        ImGui.separator();
        BuildingDistrictMassingWidgets.renderBatchMode(ctx);
    }

    private void renderSingleMode() {
        BuildingUiWidgets.beginFormPanel();
        BuildingFootprint building = ctx.selection().primary(ctx.project());
        if (building == null) {
            return;
        }
        BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr(
            "plugin.building.edit_single_meta",
            ctx.blockCountCache().blockCount(building, ctx.currentProjection()),
            building.getFloors()));

        // 实时 3D 建筑预览 + 独立样式预设浏览器入口
        ImGui.separator();
        editOrbitPreview.renderToolbar();
        String liveKey = "edit:" + building.getId() + ":" + building.generationFingerprint();
        editOrbitPreview.render(building, liveKey, 188f);
        BuildingPreset activePreset = BuildingPresetCatalog.find(building.getPresetId());
        String presetName = activePreset != null
            ? PlotI18n.tr(activePreset.labelKey())
            : PlotI18n.tr("plugin.building.browser.custom_style");
        BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.building.browser.current_preset", presetName));
        String browseLabel = presetBrowserPanel.isOpen()
            ? PlotI18n.tr("plugin.building.browser.close_button")
            : PlotI18n.tr("plugin.building.browser.open_button");
        if (ImGui.button(browseLabel + "##open_building_preset_browser", ImGui.getContentRegionAvailX(), 0f)) {
            presetBrowserPanel.toggle(building.getPresetId());
        }
        renderInlinePreviewRefresh(List.of(building));
        ImGui.separator();

        PluginSectionCard.render(
            "##bldg_sec_massing",
            PlotI18n.tr("plugin.building.section.massing"),
            summarizeMassing(building),
            PluginSectionCard.SectionTone.LEVEL_0,
            true,
            () -> renderMassingSection(building));
        PluginSectionCard.render(
            "##bldg_sec_roof",
            PlotI18n.tr("plugin.building.section.roof"),
            summarizeRoof(building),
            PluginSectionCard.SectionTone.LEVEL_1,
            false,
            () -> renderRoofSection(building));
        PluginSectionCard.render(
            "##bldg_sec_materials",
            PlotI18n.tr("plugin.building.section.materials"),
            summarizeMaterials(building),
            PluginSectionCard.SectionTone.LEVEL_1,
            false,
            () -> renderMaterialsSection(building));
        PluginSectionCard.render(
            "##bldg_sec_floor_plate",
            PlotI18n.tr("plugin.building.section.floor_plate"),
            summarizeFloorPlate(building),
            PluginSectionCard.SectionTone.LEVEL_2,
            false,
            () -> renderFloorPlateSettings(building));
        PluginSectionCard.render(
            "##bldg_sec_openings",
            PlotI18n.tr("plugin.building.section.openings"),
            summarizeOpenings(building),
            PluginSectionCard.SectionTone.LEVEL_2,
            false,
            () -> renderOpeningsSection(building));
        PluginSectionCard.render(
            "##bldg_sec_site",
            PlotI18n.tr("plugin.building.section.site"),
            summarizeSite(building),
            PluginSectionCard.SectionTone.LEVEL_2,
            false,
            () -> renderSiteSection(building));
    }

    private void renderInlinePreviewRefresh(List<BuildingFootprint> targets) {
        if (targets.isEmpty() || ctx.isDistrictPreviewBusy()) {
            return;
        }
        BuildingPreviewIdentity.Validity validity = ctx.previewValidity(targets);
        if (validity == BuildingPreviewIdentity.Validity.VALID) {
            return;
        }
        if (ImGui.button(PlotI18n.tr("plugin.building.generate.update_preview") + "##edit_inline_preview", ImGui.getContentRegionAvailX(), 0f)) {
            ctx.calculateDistrictPreview(targets, ctx.showWorldGhosts().get());
        }
    }

    private String summarizeMassing(BuildingFootprint building) {
        return PlotI18n.tr(
            "plugin.building.summary.massing",
            building.getFloors(),
            building.getFloors() * building.getFloorHeight());
    }

    private String summarizeRoof(BuildingFootprint building) {
        String roofName = switch (building.getRoofType()) {
            case FLAT -> PlotI18n.tr("plugin.building.roof_flat");
            case GABLE -> PlotI18n.tr("plugin.building.roof_gable");
            case HIP -> PlotI18n.tr("plugin.building.roof_hip");
            case NONE -> PlotI18n.tr("plugin.building.roof_none");
        };
        if (building.getRoofType().isSloped()) {
            return roofName + " " + building.getRoofPitchRatio() + ":1";
        }
        if (building.getRoofType() == RoofType.FLAT && building.isParapetEnabled()) {
            return roofName + " · " + PlotI18n.tr("plugin.building.summary.parapet_on");
        }
        return roofName;
    }

    private String summarizeMaterials(BuildingFootprint building) {
        return UIUtils.getBlockDisplayName(building.getWallMaterial().getPrimaryMaterial());
    }

    private String summarizeFloorPlate(BuildingFootprint building) {
        if (building.getFloors() < 2) {
            return null;
        }
        BuildingFloorPlateUi.SimpleTowerState state = BuildingFloorPlateUi.readState(building, canvasScale(building));
        return state.enabled() ? PlotI18n.tr("plugin.building.summary.setback_on") : null;
    }

    private String summarizeOpenings(BuildingFootprint building) {
        return PlotI18n.tr(building.isWindowsEnabled()
            ? "plugin.building.summary.windows_on"
            : "plugin.building.summary.windows_off");
    }

    private String summarizeSite(BuildingFootprint building) {
        Integer manualY = building.getManualBaseElevation();
        return manualY != null
            ? PlotI18n.tr("plugin.building.summary.site_manual", manualY)
            : PlotI18n.tr("plugin.building.summary.site_auto");
    }

    private void renderMassingSection(BuildingFootprint building) {
        int[] floors = {building.getFloors()};
        BuildingUiWidgets.SliderResult floorsSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
            "##floors", floors, BuildingFootprint.MIN_FLOORS, BuildingFootprint.MAX_FLOORS,
            "plugin.building.label.floors",
            BuildingUiWidgets.SliderValueFormat.INT,
            "hint.plot.building.floors");
        if (floorsSlider.activated()) {
            ctx.pushProjectHistory();
        }
        if (floorsSlider.changed()) {
            // 先在修改总层数前读取当前退台状态，避免 sanitizeFloorPlates 因旧 floorEnd 不匹配而静默清空退台
            BuildingCanvasScale scale = canvasScale(building);
            BuildingFloorPlateUi.SimpleTowerState previousTower = BuildingFloorPlateUi.readState(building, scale);
            building.setFloors(floors[0]);
            if (previousTower.enabled()) {
                if (building.getFloors() >= 2) {
                    BuildingFloorPlateUi.applySimpleTower(
                        building,
                        Math.min(previousTower.towerStartFloor(), Math.max(1, building.getFloors() - 1)),
                        previousTower.insetDistance(),
                        scale);
                } else {
                    BuildingFloorPlateUi.clearFloorPlates(building);
                }
            }
            building.clampWindowToFloorHeight();
            ctx.invalidatePreview();
        }

        int[] floorHeight = {building.getFloorHeight()};
        BuildingUiWidgets.SliderResult floorHeightSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
            "##floor_height", floorHeight, 2, 16,
            "plugin.building.label.floor_height",
            BuildingUiWidgets.SliderValueFormat.GRID,
            "hint.plot.building.floor_height");
        if (floorHeightSlider.activated()) {
            ctx.pushProjectHistory();
        }
        if (floorHeightSlider.changed()) {
            building.setFloorHeight(floorHeight[0]);
            building.clampWindowToFloorHeight();
            ctx.invalidatePreview();
        }

        int[] wallThickness = {building.getWallThickness()};
        BuildingUiWidgets.SliderResult wallThicknessSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
            "##wall_thickness", wallThickness, 1, 8,
            "plugin.building.label.wall_thickness",
            BuildingUiWidgets.SliderValueFormat.GRID,
            "hint.plot.building.wall_thickness");
        if (wallThicknessSlider.activated()) {
            ctx.pushProjectHistory();
        }
        if (wallThicknessSlider.changed()) {
            building.setWallThickness(wallThickness[0]);
            ctx.invalidatePreview();
        }

    }

    private void renderRoofSection(BuildingFootprint building) {
        renderRoofTypeSelector(building);
        if (building.getRoofType().isSloped()) {
            int[] pitch = {building.getRoofPitchRatio()};
            BuildingUiWidgets.SliderResult pitchSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
                "##roof_pitch", pitch, 1, 16,
                "plugin.building.label.roof_pitch",
                BuildingUiWidgets.SliderValueFormat.ROOF_PITCH,
                "hint.plot.building.roof_pitch");
            if (pitchSlider.activated()) {
                ctx.pushProjectHistory();
            }
            if (pitchSlider.changed()) {
                building.setRoofPitchRatio(pitch[0]);
            }
            if (pitchSlider.deactivatedAfterEdit()) {
                building.refreshSlopedRoofEligibility();
                ctx.invalidatePreview();
            }

            int[] eaves = {building.getRoofEaves()};
            BuildingUiWidgets.SliderResult eavesSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
                "##roof_eaves", eaves, 0, 5,
                "plugin.building.label.roof_eaves",
                BuildingUiWidgets.SliderValueFormat.GRID,
                "hint.plot.building.roof_eaves");
            if (eavesSlider.activated()) {
                ctx.pushProjectHistory();
            }
            if (eavesSlider.changed()) {
                building.setRoofEaves(eaves[0]);
            }
            if (eavesSlider.deactivatedAfterEdit()) {
                building.refreshSlopedRoofEligibility();
                ctx.invalidatePreview();
            }
        }
        if (building.getRoofType() == RoofType.FLAT) {
            ImBoolean parapetEnabled = new ImBoolean(building.isParapetEnabled());
            if (ImGui.checkbox(PlotI18n.tr("plugin.building.parapet_enabled"), parapetEnabled)) {
                ctx.pushProjectHistory();
                building.setParapetEnabled(parapetEnabled.get());
                ctx.invalidatePreview();
            }
            if (building.isParapetEnabled()) {
                int[] parapetH = {building.getParapetHeight()};
                BuildingUiWidgets.SliderResult parapetSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
                    "##parapet_height", parapetH, 1, 4,
                    "plugin.building.label.parapet_height",
                    BuildingUiWidgets.SliderValueFormat.GRID,
                    null);
                if (parapetSlider.activated()) {
                    ctx.pushProjectHistory();
                }
                if (parapetSlider.changed()) {
                    building.setParapetHeight(parapetH[0]);
                    ctx.invalidatePreview();
                }
                String currentParapetMat = building.getParapetMaterial() != null && !building.getParapetMaterial().isBlank()
                    ? building.getParapetMaterial()
                    : building.getWallMaterial().getPrimaryMaterial();
                BuildingUiWidgets.renderMaterialButton(
                    ctx,
                    PlotI18n.tr("plugin.building.parapet_material"),
                    currentParapetMat,
                    blockId -> {
                        ctx.pushProjectHistory();
                        building.setParapetMaterial(blockId);
                        ctx.invalidatePreview();
                    });
            }
        }
    }

    private void renderMaterialsSection(BuildingFootprint building) {
        BuildingUiWidgets.renderMaterialMixButton(ctx, PlotI18n.tr("plugin.building.wall_material"), building.getWallMaterial(),
            mix -> {
                ctx.pushProjectHistory();
                building.setWallMaterial(mix);
                ctx.invalidatePreview();
            });
        BuildingUiWidgets.renderMaterialMixButton(ctx, PlotI18n.tr("plugin.building.floor_material"), building.getFloorMaterial(),
            mix -> {
                ctx.pushProjectHistory();
                building.setFloorMaterial(mix);
                ctx.invalidatePreview();
            });
        BuildingUiWidgets.renderMaterialButton(ctx, PlotI18n.tr("plugin.building.window_material"), building.getWindowMaterial(),
            blockId -> {
                ctx.pushProjectHistory();
                building.setWindowMaterial(blockId);
                ctx.invalidatePreview();
            });
        if (building.getWindowBalconyDepth() > 0) {
            BuildingUiWidgets.renderMaterialButton(ctx, PlotI18n.tr("plugin.building.balcony_slab_material"),
                building.getBalconySlabMaterial(),
                blockId -> {
                    ctx.pushProjectHistory();
                    building.setBalconySlabMaterial(blockId);
                    ctx.invalidatePreview();
                });
        }
        BuildingUiWidgets.renderMaterialButton(ctx, PlotI18n.tr("plugin.building.roof_material"), building.getRoofMaterial(),
            blockId -> {
                ctx.pushProjectHistory();
                building.setRoofMaterial(blockId);
                ctx.invalidatePreview();
            });
        BuildingUiWidgets.renderMaterialButton(ctx, PlotI18n.tr("plugin.building.foundation_material"),
            building.getFoundationFillMaterial(),
            blockId -> {
                ctx.pushProjectHistory();
                building.setFoundationFillMaterial(blockId);
                ctx.invalidatePreview();
            });
        UIUtils.renderEngineeringTooltip("hint.plot.building.foundation_material");
    }

    private void renderOpeningsSection(BuildingFootprint building) {
        renderWindowSettings(building);
    }

    private void renderSiteSection(BuildingFootprint building) {
        ctx.manualElevationRef().set(building.getManualBaseElevation() != null);
        if (ImGui.checkbox(PlotI18n.tr("plugin.building.manual_elevation"), ctx.manualElevationRef())) {
            ctx.pushProjectHistory();
            if (ctx.manualElevationRef().get()) {
                var padInfo = BuildingSiteElevationResolver.describePadLink(building);
                int initialY = padInfo != null && padInfo.resolvedElevation() != null
                    ? padInfo.resolvedElevation()
                    : 64;
                building.setManualBaseElevation(initialY);
            } else {
                building.setManualBaseElevation(null);
            }
            ctx.invalidatePreview();
        }
        UIUtils.renderEngineeringTooltip("hint.plot.building.manual_elevation");
        if (ctx.manualElevationRef().get()) {
            int[] yRange = BuildingUiWidgets.worldHeightRange(ctx);
            int initial = building.getManualBaseElevation() != null ? building.getManualBaseElevation() : 64;
            int[] elevation = {Math.max(yRange[0], Math.min(yRange[1], initial))};
            BuildingUiWidgets.SliderResult elevationSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
                "##base_elevation", elevation, yRange[0], yRange[1],
                "plugin.building.label.base_elevation",
                BuildingUiWidgets.SliderValueFormat.ELEVATION_Y,
                "hint.plot.building.base_elevation");
            if (elevationSlider.activated()) {
                ctx.pushProjectHistory();
            }
            if (elevationSlider.changed()) {
                building.setManualBaseElevation(elevation[0]);
                ctx.invalidatePreview();
            }
        }
        renderEarthworkPadElevationHint(building);
    }

    private void renderFloorPlateSettings(BuildingFootprint building) {
        if (building.getFloors() < 2) {
            BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.building.floor_plate_setback_requires_floors"));
            return;
        }

        BuildingCanvasScale canvasScale = canvasScale(building);
        BuildingFloorPlateUi.SimpleTowerState state = BuildingFloorPlateUi.readState(building, canvasScale);
        boolean canSetback = BuildingFloorPlateUi.canSetback(canvasScale, building.getOuterPoints());
        ImBoolean setbackEnabled = new ImBoolean(state.enabled());

        if (!canSetback) {
            BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.building.floor_plate_cannot_setback"));
            return;
        }

        if (ImGui.checkbox(PlotI18n.tr("plugin.building.floor_plate_upper_setback"), setbackEnabled)) {
            ctx.pushProjectHistory();
            if (setbackEnabled.get()) {
                BuildingFloorPlateUi.applySimpleTower(
                    building,
                    state.towerStartFloor(),
                    state.insetDistance(),
                    canvasScale);
            } else {
                BuildingFloorPlateUi.clearFloorPlates(building);
            }
            ctx.invalidatePreview();
        }
        UIUtils.renderEngineeringTooltip("hint.plot.building.floor_plate_setback");

        if (!setbackEnabled.get()) {
            return;
        }

        // 1-based 楼层显示（1 表示首层，2 表示从第 2 层起退台，避免 0-based 差 1 层误解）
        int[] towerStartDisplay = {state.towerStartFloor() + 1};
        BuildingUiWidgets.SliderResult towerStartSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
            "##floor_plate_tower_start",
            towerStartDisplay,
            2,
            Math.max(2, building.getFloors()),
            "plugin.building.label.floor_plate_tower_start",
            BuildingUiWidgets.SliderValueFormat.INT,
            "hint.plot.building.floor_plate_setback");
        if (towerStartSlider.activated()) {
            ctx.pushProjectHistory();
        }

        int maxInset = BuildingFloorPlateUi.sliderMaxInset(canvasScale, building.getOuterPoints());
        int insetBlocks = (int) Math.round(
            BuildingFloorPlateUi.clampInsetBlocks(canvasScale, building.getOuterPoints(), state.insetDistance()));
        int[] inset = {Math.max(1, Math.min(insetBlocks, maxInset))};
        BuildingUiWidgets.SliderResult insetSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
            "##floor_plate_inset",
            inset,
            1,
            maxInset,
            "plugin.building.label.floor_plate_inset",
            BuildingUiWidgets.SliderValueFormat.GRID,
            "hint.plot.building.floor_plate_setback");
        if (insetSlider.activated()) {
            ctx.pushProjectHistory();
        }

        if (towerStartSlider.changed() || insetSlider.changed()) {
            BuildingFloorPlateUi.applySimpleTower(building, towerStartDisplay[0] - 1, inset[0], canvasScale);
            ctx.invalidatePreview();
        }
    }

    private void renderWindowSettings(BuildingFootprint building) {
        building.clampWindowToFloorHeight();
        int floorHeight = building.getFloorHeight();

        ImBoolean windowsEnabled = new ImBoolean(building.isWindowsEnabled());
        if (ImGui.checkbox(PlotI18n.tr("plugin.building.windows_enabled"), windowsEnabled)) {
            ctx.pushProjectHistory();
            building.setWindowsEnabled(windowsEnabled.get());
            ctx.invalidatePreview();
        }
        UIUtils.renderEngineeringTooltip("hint.plot.building.windows_enabled");

        if (!building.isWindowsEnabled()) {
            return;
        }

        int[] windowWidth = {building.getWindowWidth()};
        BuildingUiWidgets.SliderResult windowWidthSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
            "##window_width", windowWidth, 1, BuildingFootprint.MAX_WINDOW_WIDTH,
            "plugin.building.label.window_width",
            BuildingUiWidgets.SliderValueFormat.GRID,
            "hint.plot.building.window_width");
        if (windowWidthSlider.activated()) {
            ctx.pushProjectHistory();
        }
        if (windowWidthSlider.changed()) {
            building.setWindowWidth(windowWidth[0]);
            ctx.invalidatePreview();
        }
        int[] windowPier = {building.getWindowPierWidth()};
        BuildingUiWidgets.SliderResult windowPierSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
            "##window_pier", windowPier, 0, 32,
            "plugin.building.label.window_pier_width",
            BuildingUiWidgets.SliderValueFormat.GRID,
            "hint.plot.building.window_pier_width");
        if (windowPierSlider.activated()) {
            ctx.pushProjectHistory();
        }
        if (windowPierSlider.changed()) {
            building.setWindowPierWidth(windowPier[0]);
            ctx.invalidatePreview();
        }
        int[] windowHeight = {building.getWindowHeight()};
        BuildingUiWidgets.SliderResult windowHeightSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
            "##window_height", windowHeight, 1, floorHeight,
            "plugin.building.label.window_height",
            BuildingUiWidgets.SliderValueFormat.GRID,
            "hint.plot.building.window_height");
        if (windowHeightSlider.activated()) {
            ctx.pushProjectHistory();
        }
        if (windowHeightSlider.changed()) {
            building.setWindowHeight(windowHeight[0]);
            building.clampWindowToFloorHeight();
            ctx.invalidatePreview();
        }
        int[] windowSill = {building.getWindowSillHeight()};
        BuildingUiWidgets.SliderResult windowSillSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
            "##window_sill", windowSill, 0, floorHeight,
            "plugin.building.label.window_sill",
            BuildingUiWidgets.SliderValueFormat.GRID,
            "hint.plot.building.window_sill");
        if (windowSillSlider.activated()) {
            ctx.pushProjectHistory();
        }
        if (windowSillSlider.changed()) {
            building.setWindowSillHeight(windowSill[0]);
            building.clampWindowToFloorHeight();
            ctx.invalidatePreview();
        }

        int[] balconyDepth = {building.getWindowBalconyDepth()};
        BuildingUiWidgets.SliderResult balconyDepthSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
            "##window_balcony_depth", balconyDepth, 0, 5,
            "plugin.building.label.window_balcony_depth",
            BuildingUiWidgets.SliderValueFormat.GRID,
            "hint.plot.building.window_balcony_depth");
        if (balconyDepthSlider.activated()) {
            ctx.pushProjectHistory();
        }
        if (balconyDepthSlider.changed()) {
            building.setWindowBalconyDepth(balconyDepth[0]);
            ctx.invalidatePreview();
        }
    }

    static void renderEarthworkPadElevationHint(BuildingFootprint building) {
        var status = BuildingSiteElevationResolver.describePadLink(building);
        if (!status.isLinked()) {
            return;
        }
        boolean manual = building.getManualBaseElevation() != null;
        switch (status.mode()) {
            case EARTHWORK_OWNED -> {
                if (manual) {
                    if (status.resolvedElevation() != null) {
                        BuildingUiWidgets.textColoredWrapped(PluginUiColors.WARNING, PlotI18n.tr(
                            "plugin.building.manual_overrides_earthwork_pad",
                            status.resolvedElevation()));
                    } else {
                        BuildingUiWidgets.textColoredWrapped(PluginUiColors.WARNING,
                            PlotI18n.tr("plugin.building.manual_overrides_earthwork_pad_pending"));
                    }
                } else if (status.resolvedElevation() != null) {
                    BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr(
                        "plugin.building.earthwork_pad_controls_base",
                        status.resolvedElevation(),
                        status.zoneName()));
                } else {
                    BuildingUiWidgets.textColoredWrapped(PluginUiColors.WARNING, PlotI18n.tr(
                        "plugin.building.earthwork_pad_unresolved_using_terrain",
                        status.zoneName()));
                }
            }
            case BUILDING_LINKED -> BuildingUiWidgets.textColoredWrapped(PluginUiColors.HINT_GRAY, PlotI18n.tr(
                "plugin.building.earthwork_pad_follows_building",
                status.zoneName()));
            default -> {
            }
        }
    }
    private void renderRoofTypeSelector(BuildingFootprint building) {
        BuildingFootprint.RoofType[] roofTypes = BuildingFootprint.RoofType.values();
        String[] labels = {
            PlotI18n.tr("plugin.building.roof_flat"),
            PlotI18n.tr("plugin.building.roof_gable"),
            PlotI18n.tr("plugin.building.roof_hip"),
            PlotI18n.tr("plugin.building.roof_none")
        };
        ImInt roofTypeIndex = new ImInt(building.getRoofType().ordinal());
        if (BuildingUiWidgets.comboWithRightLabel("##roof_type", "plugin.building.roof_type", roofTypeIndex, labels)) {
            int index = roofTypeIndex.get();
            if (index >= 0 && index < roofTypes.length) {
                ctx.pushProjectHistory();
                building.setRoofType(roofTypes[index]);
                if (building.getRoofType().isSloped()) {
                    building.refreshSlopedRoofEligibility();
                }
                ctx.invalidatePreview();
            }
        }
        UIUtils.renderEngineeringTooltip("hint.plot.building.roof_type");
        Boolean slopedEligible = building.peekSlopedRoofEligibility();
        if (building.getRoofType().isSloped()
                && slopedEligible != null
                && !slopedEligible) {
            BuildingUiWidgets.textColoredWrapped(PluginUiColors.WARNING, PlotI18n.tr("plugin.building.roof_rect_hint"));
        }
    }
    private BuildingCanvasScale canvasScale(BuildingFootprint building) {
        int frame = ImGui.getFrameCount();
        String buildingId = building.getId();
        if (frame == canvasScaleFrame && buildingId.equals(canvasScaleBuildingId) && cachedCanvasScale != null) {
            return cachedCanvasScale;
        }
        cachedCanvasScale = BuildingCanvasScale.capture(ctx.host().coordinates(), building.getOuterPoints());
        canvasScaleBuildingId = buildingId;
        canvasScaleFrame = frame;
        return cachedCanvasScale;
    }
}
