package com.plot.plugin.building.preset;

import com.plot.api.geometry.Vec2d;
import com.plot.api.world.SnapshotCoordinateService;
import com.plot.core.material.MaterialMix;
import com.plot.plugin.building.generation.BuildingCanvasScale;
import com.plot.plugin.building.model.BuildingFootprint;
import com.plot.plugin.building.model.BuildingFootprint.RoofType;
import com.plot.plugin.building.ui.BuildingFloorPlateUi;

import java.util.List;

/** 内置建筑样式预设（层数、层高、屋顶、女儿墙、材质、开窗、阳台与裙房退台）。 */
public record BuildingPreset(
        String id,
        String labelKey,
        String descriptionKey,
        Category category,
        int floors,
        int floorHeight,
        int wallThickness,
        RoofType roofType,
        int roofPitchRatio,
        int roofEaves,
        boolean parapetEnabled,
        int parapetHeight,
        String parapetMaterial,
        MaterialMix wallMaterial,
        MaterialMix floorMaterial,
        String roofMaterial,
        String windowMaterial,
        String balconySlabMaterial,
        String foundationMaterial,
        boolean windowsEnabled,
        int windowWidth,
        int windowPierWidth,
        int windowHeight,
        int windowSillHeight,
        int windowBalconyDepth,
        boolean setbackEnabled,
        int setbackStartFloor,
        int setbackInsetBlocks) {

    public enum Category {
        RESIDENTIAL("plugin.building.preset.cat.residential"),
        COMMERCIAL("plugin.building.preset.cat.commercial"),
        CIVIC("plugin.building.preset.cat.civic"),
        INDUSTRIAL("plugin.building.preset.cat.industrial");

        private final String labelKey;

        Category(String labelKey) {
            this.labelKey = labelKey;
        }

        public String labelKey() {
            return labelKey;
        }
    }

    /** 将预设完整应用到目标建筑轮廓。 */
    public void applyTo(BuildingFootprint building, BuildingCanvasScale scale) {
        if (building == null) {
            return;
        }
        building.setPresetId(id);
        building.setFloors(floors);
        building.setFloorHeight(floorHeight);
        building.setWallThickness(wallThickness);
        building.setRoofType(roofType);
        building.setRoofPitchRatio(roofPitchRatio);
        building.setRoofEaves(roofEaves);
        building.setParapetEnabled(parapetEnabled);
        building.setParapetHeight(parapetHeight);
        building.setParapetMaterial(parapetMaterial);
        building.setWallMaterial(wallMaterial);
        building.setFloorMaterial(floorMaterial);
        building.setRoofMaterial(roofMaterial);
        building.setWindowMaterial(windowMaterial);
        building.setBalconySlabMaterial(balconySlabMaterial);
        building.setFoundationFillMaterial(foundationMaterial);
        building.setWindowsEnabled(windowsEnabled);
        building.setWindowWidth(windowWidth);
        building.setWindowPierWidth(windowPierWidth);
        building.setWindowHeight(windowHeight);
        building.setWindowSillHeight(windowSillHeight);
        building.setWindowBalconyDepth(windowBalconyDepth);
        building.clampWindowToFloorHeight();

        BuildingCanvasScale effectiveScale = scale != null
            ? scale
            : BuildingCanvasScale.capture(SnapshotCoordinateService.uniformScale(1.0), building.getOuterPoints());
        if (setbackEnabled && floors >= 2
                && BuildingFloorPlateUi.canSetback(effectiveScale, building.getOuterPoints())) {
            int clampedStart = Math.max(1, Math.min(setbackStartFloor, floors - 1));
            BuildingFloorPlateUi.applySimpleTower(building, clampedStart, setbackInsetBlocks, effectiveScale);
        } else {
            BuildingFloorPlateUi.clearFloorPlates(building);
        }
        building.refreshSlopedRoofEligibility();
    }

    /** 构造标准 14×10 示例建筑轮廓（供预设卡片与 3D 预览器展示）。 */
    public BuildingFootprint createPreviewFootprint() {
        List<Vec2d> pts = List.of(
            new Vec2d(0, 0),
            new Vec2d(14, 0),
            new Vec2d(14, 10),
            new Vec2d(0, 10));
        BuildingFootprint sample = new BuildingFootprint(pts, false);
        sample.setManualBaseElevation(0);
        applyTo(sample, BuildingCanvasScale.capture(SnapshotCoordinateService.uniformScale(1.0), pts));
        return sample;
    }
}
