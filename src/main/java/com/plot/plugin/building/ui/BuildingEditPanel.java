package com.plot.plugin.building.ui;

import com.plot.plugin.building.BuildingListHelper;
import com.plot.plugin.building.generation.BuildingCanvasScale;
import com.plot.plugin.building.model.BuildingFootprint;
import com.plot.plugin.building.site.BuildingSiteElevationResolver;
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
    private int canvasScaleFrame = -1;
    private String canvasScaleBuildingId = "";
    private BuildingCanvasScale cachedCanvasScale;

    public BuildingEditPanel(BuildingUiContext ctx) {
        this.ctx = ctx;
    }

    public void render() {
        ctx.selection().retainExisting(ctx.project());
        if (ctx.project().getBuildingCount() == 0) {
            ImGui.textColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.building.select_building_hint"));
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
        ImGui.text(PlotI18n.tr("plugin.building.edit_batch_title", ctx.selection().size()));
        ImGui.textColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.building.edit_batch_hint"));
        ImGui.separator();
        BuildingDistrictMassingWidgets.renderBatchMode(ctx);
    }

    private void renderSingleMode() {
        BuildingUiWidgets.beginFormPanel();
        BuildingUiWidgets.renderBuildingSelector(ctx, "plugin.building.building_name");
        BuildingFootprint building = ctx.selection().primary(ctx.project());
        if (building == null) {
            return;
        }
        ImGui.textColored(PluginUiColors.HINT_GRAY, PlotI18n.tr(
            "plugin.building.edit_single_meta",
            ctx.blockCountCache().blockCount(building, ctx.currentProjection()),
            building.getFloors()));
        ImGui.separator();

        if (ImGui.collapsingHeader(
                PlotI18n.tr("plugin.building.section.massing"),
                ImGuiTreeNodeFlags.DefaultOpen)) {
            renderMassingSection(building);
        }
        if (ImGui.collapsingHeader(PlotI18n.tr("plugin.building.section.roof"))) {
            renderRoofSection(building);
        }
        if (ImGui.collapsingHeader(PlotI18n.tr("plugin.building.section.materials"))) {
            renderMaterialsSection(building);
        }
        if (ImGui.collapsingHeader(PlotI18n.tr("plugin.building.section.floor_plate"))) {
            renderFloorPlateSettings(building);
        }
        if (ImGui.collapsingHeader(PlotI18n.tr("plugin.building.section.openings"))) {
            renderOpeningsSection(building);
        }
        if (ImGui.collapsingHeader(PlotI18n.tr("plugin.building.section.site"))) {
            renderSiteSection(building);
        }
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
            building.setFloors(floors[0]);
            BuildingFloorPlateUi.SimpleTowerState tower = BuildingFloorPlateUi.readState(building, canvasScale(building));
            if (tower.enabled()) {
                BuildingFloorPlateUi.applySimpleTower(
                    building,
                    Math.min(tower.towerStartFloor(), Math.max(1, building.getFloors() - 1)),
                    tower.insetDistance(),
                    canvasScale(building));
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
        BuildingUiWidgets.renderMaterialButton(ctx, PlotI18n.tr("plugin.building.balcony_slab_material"),
            building.getBalconySlabMaterial(),
            blockId -> {
                ctx.pushProjectHistory();
                building.setBalconySlabMaterial(blockId);
                ctx.invalidatePreview();
            });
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
                building.setManualBaseElevation(64);
            } else {
                building.setManualBaseElevation(null);
            }
            ctx.invalidatePreview();
        }
        UIUtils.renderEngineeringTooltip("hint.plot.building.manual_elevation");
        if (ctx.manualElevationRef().get()) {
            int initial = building.getManualBaseElevation() != null ? building.getManualBaseElevation() : 64;
            int[] elevation = {initial};
            BuildingUiWidgets.SliderResult elevationSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
                "##base_elevation", elevation, -64, 320,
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
            ImGui.textColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.building.floor_plate_setback_requires_floors"));
            return;
        }

        BuildingCanvasScale canvasScale = canvasScale(building);
        BuildingFloorPlateUi.SimpleTowerState state = BuildingFloorPlateUi.readState(building, canvasScale);
        boolean canSetback = BuildingFloorPlateUi.canSetback(canvasScale, building.getOuterPoints());
        ImBoolean setbackEnabled = new ImBoolean(state.enabled());

        if (!canSetback) {
            ImGui.textColored(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.building.floor_plate_cannot_setback"));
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

        int[] towerStart = {state.towerStartFloor()};
        BuildingUiWidgets.SliderResult towerStartSlider = BuildingUiWidgets.sliderIntWithRightLabelResult(
            "##floor_plate_tower_start",
            towerStart,
            1,
            Math.max(1, building.getFloors() - 1),
            "plugin.building.label.floor_plate_tower_start",
            BuildingUiWidgets.SliderValueFormat.INT,
            null);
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
            null);
        if (insetSlider.activated()) {
            ctx.pushProjectHistory();
        }

        if (towerStartSlider.changed() || insetSlider.changed()) {
            BuildingFloorPlateUi.applySimpleTower(building, towerStart[0], inset[0], canvasScale);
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
                        ImGui.textColored(PluginUiColors.WARNING, PlotI18n.tr(
                            "plugin.building.manual_overrides_earthwork_pad",
                            status.resolvedElevation()));
                    } else {
                        ImGui.textColored(PluginUiColors.WARNING,
                            PlotI18n.tr("plugin.building.manual_overrides_earthwork_pad_pending"));
                    }
                } else if (status.resolvedElevation() != null) {
                    ImGui.textColored(PluginUiColors.HINT_GRAY, PlotI18n.tr(
                        "plugin.building.earthwork_pad_controls_base",
                        status.resolvedElevation(),
                        status.zoneName()));
                } else {
                    ImGui.textColored(PluginUiColors.WARNING, PlotI18n.tr(
                        "plugin.building.earthwork_pad_unresolved_using_terrain",
                        status.zoneName()));
                }
            }
            case BUILDING_LINKED -> ImGui.textColored(PluginUiColors.HINT_GRAY, PlotI18n.tr(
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
            ImGui.textColored(PluginUiColors.WARNING, PlotI18n.tr("plugin.building.roof_rect_hint"));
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
