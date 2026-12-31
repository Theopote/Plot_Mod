package com.plot.plugin.road.ui;

import com.plot.core.material.MaterialMix;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.SlopeFormatUtils;
import com.plot.plugin.road.lamp.RoadLampPlacement;
import com.plot.plugin.road.pipeline.construction.RoadConstructionMaterialPolicy;
import com.plot.plugin.road.pipeline.construction.RoadConstructionMaterialPolicy.MaterialRole;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.section.CenterLineStyle;
import com.plot.plugin.road.model.section.CrossSectionDraft;
import com.plot.plugin.road.model.section.CrossSectionGeometryRules;
import com.plot.plugin.road.model.section.RoadsideEdgeMode;
import com.plot.utils.PlotI18n;

/**
 * 横断面草稿读写：认领/批量只写 draft；单条道路编辑同步到 {@link Road} 并附带继承钩子。
 */
public final class CrossSectionDraftMutator {
    private final CrossSectionDraft draft;
    private final Runnable onChanged;
    private final CrossSectionDraftFieldHooks hooks;
    private final Road road;
    private final RoadSystemConfig config;
    private RoadLampPlacement inheritedStationLighting;
    /** 变截面编辑：路灯始终整路继承，禁止在此面板改无效的旧间距字段。 */
    private boolean inheritRoadLighting;
    private String lastMaterialWarning;
    private String lastGeometryWarning;

    private CrossSectionDraftMutator(
            CrossSectionDraft draft,
            Runnable onChanged,
            CrossSectionDraftFieldHooks hooks,
            Road road,
            RoadSystemConfig config) {
        this.draft = draft;
        this.onChanged = onChanged;
        this.hooks = hooks != null ? hooks : CrossSectionDraftFieldHooks.NONE;
        this.road = road;
        this.config = config;
    }

    public static CrossSectionDraftMutator forDraft(CrossSectionDraft draft, Runnable onChanged) {
        return new CrossSectionDraftMutator(draft, onChanged, CrossSectionDraftFieldHooks.NONE, null, null);
    }

    public static CrossSectionDraftMutator forDraftWithHistory(CrossSectionDraft draft, Runnable onHistory) {
        return forDraftWithHistory(draft, onHistory, null);
    }

    /**
     * @param onChanged 字段实际变更后回调（可用于脏标记）；与 {@code onHistory}（激活时压检查点）独立。
     */
    public static CrossSectionDraftMutator forDraftWithHistory(
            CrossSectionDraft draft,
            Runnable onHistory,
            Runnable onChanged) {
        CrossSectionDraftFieldHooks hooks = onHistory != null
            ? new DraftHistoryHooks(onHistory)
            : CrossSectionDraftFieldHooks.NONE;
        return new CrossSectionDraftMutator(draft, onChanged, hooks, null, null);
    }

    public static CrossSectionDraftMutator forRoad(
            Road road,
            RoadSystemConfig config,
            Runnable onHistory) {
        CrossSectionDraft draft = CrossSectionDraft.fromRoad(road, config);
        CrossSectionDraftFieldHooks hooks = new RoadFieldHooks(onHistory);
        return new CrossSectionDraftMutator(draft, null, hooks, road, config);
    }

    public CrossSectionDraft draft() {
        return draft;
    }

    public String lastMaterialWarning() {
        return lastMaterialWarning;
    }

    public String lastGeometryWarning() {
        return lastGeometryWarning;
    }

    public CrossSectionDraftFieldHooks hooks() {
        return hooks;
    }

    public boolean isRoadEdit() {
        return road != null;
    }

    public void setLaneCount(int laneCount) {
        draft.setLaneCount(laneCount);
        // 清分车道覆盖，与均匀单车道宽滑条语义一致。
        draft.setDefaultLaneWidth(draft.defaultLaneWidth());
        if (laneCount <= 1) {
            draft.setLaneDividers(false);
            draft.setCenterLineStyle(CenterLineStyle.NONE);
        }
        if (road != null) {
            road.setLaneCount(laneCount);
            if (laneCount <= 1) {
                road.setLaneDividers(false);
                road.setCenterLineStyle(CenterLineStyle.NONE);
            }
            road.getCrossSection().getCarriageway().applyUniformDefaultLaneWidth(draft.defaultLaneWidth());
            syncRoadCarriagewayWidth();
        }
        syncMedianFromMarkings();
        notifyChanged();
    }

    public void setWidth(int width) {
        draft.setWidth(width);
        if (road != null) {
            road.setWidth(width);
        }
        syncMedianFromMarkings();
        notifyChanged();
    }

    public void setDefaultLaneWidth(int laneWidth) {
        draft.setDefaultLaneWidth(laneWidth);
        if (road != null) {
            // 必须清掉道路上残留的显式分车道宽，否则 resolve 仍用旧值，预览总宽不跟着变。
            road.getCrossSection().getCarriageway().applyUniformDefaultLaneWidth(laneWidth);
            syncRoadCarriagewayWidth();
        }
        notifyChanged();
    }

    public void setLaneWidthAt(int index, int laneWidth) {
        draft.setLaneWidthAt(index, laneWidth);
        if (road != null) {
            road.getCrossSection().getCarriageway().setLaneWidthAt(index, laneWidth);
            syncRoadCarriagewayWidth();
        }
        notifyChanged();
    }

    public void setMaterial(MaterialMix material) {
        MaterialMix safe = RoadConstructionMaterialPolicy.resolve(
            material,
            MaterialRole.CARRIAGEWAY,
            this::noteMaterialReplacement);
        draft.setMaterial(safe);
        if (road != null) {
            road.setMaterial(safe);
        }
        notifyChanged();
    }

    public void setIncludeShoulder(boolean includeShoulder) {
        draft.setIncludeShoulder(includeShoulder);
        if (road != null) {
            road.setIncludeShoulder(includeShoulder);
        }
        notifyChanged();
    }

    public void setShoulderWidth(int shoulderWidth) {
        draft.setShoulderWidth(shoulderWidth);
        if (road != null) {
            road.setShoulderWidth(shoulderWidth);
        }
        notifyChanged();
    }

    public void setIncludeSlopeBatter(boolean includeSlopeBatter) {
        draft.setIncludeSlopeBatter(includeSlopeBatter);
        if (road != null) {
            road.setIncludeSlopeBatter(includeSlopeBatter);
        }
        notifyChanged();
    }

    public void setRoadsideEdgeMode(RoadsideEdgeMode mode) {
        draft.setRoadsideEdgeMode(mode);
        if (road != null) {
            road.setRoadsideEdgeMode(mode);
        }
        notifyChanged();
    }

    public void setRetainingWallMaterial(String wallMaterial) {
        String safe = sanitizeStoredMaterial(wallMaterial, MaterialRole.CUT_SLOPE);
        draft.setRetainingWallMaterial(safe);
        if (road != null) {
            road.setRetainingWallMaterial(safe);
        }
        notifyChanged();
    }

    public void setFillSlopeRatio(float fillSlopeRatio) {
        draft.setFillSlopeRatio(fillSlopeRatio);
        if (road != null) {
            road.setFillSlopeRatio(fillSlopeRatio);
        }
        notifyChanged();
    }

    public void setCutSlopeRatio(float cutSlopeRatio) {
        draft.setCutSlopeRatio(cutSlopeRatio);
        if (road != null) {
            road.setCutSlopeRatio(cutSlopeRatio);
        }
        notifyChanged();
    }

    public void setFillSlopeMaterial(String fillSlopeMaterial) {
        String safe = sanitizeStoredMaterial(fillSlopeMaterial, MaterialRole.FILL_SLOPE);
        draft.setFillSlopeMaterial(safe);
        if (road != null) {
            road.setFillSlopeMaterial(safe);
        }
        notifyChanged();
    }

    public void setCutSlopeMaterial(String cutSlopeMaterial) {
        String safe = sanitizeStoredMaterial(cutSlopeMaterial, MaterialRole.CUT_SLOPE);
        draft.setCutSlopeMaterial(safe);
        if (road != null) {
            road.setCutSlopeMaterial(safe);
        }
        notifyChanged();
    }

    public void setIncludeSidewalk(boolean includeSidewalk) {
        draft.setIncludeSidewalk(includeSidewalk);
        if (road != null) {
            road.setIncludeSidewalk(includeSidewalk);
        }
        notifyChanged();
    }

    public void setSidewalkWidth(int sidewalkWidth) {
        draft.setSidewalkWidth(sidewalkWidth);
        if (road != null) {
            road.setSidewalkWidth(sidewalkWidth);
        }
        notifyChanged();
    }

    public void setSidewalkMaterial(String sidewalkMaterial) {
        String safe = sanitizeStoredMaterial(sidewalkMaterial, MaterialRole.SIDEWALK);
        draft.setSidewalkMaterial(safe);
        if (road != null) {
            road.setSidewalkMaterial(safe);
        }
        notifyChanged();
    }

    public void setIncludeBikeLane(boolean includeBikeLane) {
        draft.setIncludeBikeLane(includeBikeLane);
        if (road != null) {
            road.setIncludeBikeLane(includeBikeLane);
        }
        notifyChanged();
    }

    public void setBikeLaneWidth(int bikeLaneWidth) {
        draft.setBikeLaneWidth(bikeLaneWidth);
        if (road != null) {
            road.setBikeLaneWidth(bikeLaneWidth);
        }
        notifyChanged();
    }

    public void setShoulderMaterial(String shoulderMaterial) {
        String safe = sanitizeStoredMaterial(shoulderMaterial, MaterialRole.SHOULDER);
        draft.setShoulderMaterial(safe);
        if (road != null) {
            road.setShoulderMaterial(safe);
        }
        notifyChanged();
    }

    public void setBikeLaneMaterial(String bikeLaneMaterial) {
        String safe = sanitizeStoredMaterial(bikeLaneMaterial, MaterialRole.BIKE_LANE);
        draft.setBikeLaneMaterial(safe);
        if (road != null) {
            road.setBikeLaneMaterial(safe);
        }
        notifyChanged();
    }

    public void setMedianMaterial(String medianMaterial) {
        String safe = sanitizeStoredMaterial(medianMaterial, MaterialRole.MEDIAN);
        draft.setMedianMaterial(safe);
        if (road != null) {
            road.setMedianMaterial(safe);
        }
        notifyChanged();
    }

    public void setIncludeMedian(boolean includeMedian) {
        draft.setIncludeMedian(includeMedian);
        syncMedianFromMarkings();
        if (road != null) {
            road.setIncludeMedian(draft.includeMedian());
            if (draft.includeMedian()) {
                road.setMedianWidth(draft.medianWidth());
                road.setMedianHeight(draft.medianHeight());
            }
        }
        notifyChanged();
    }

    public void setMedianWidth(int medianWidth) {
        // 宽度已改为标线派生；保留入口以免旧调用断裂，实际仍走 sync。
        draft.setMedianWidth(Math.max(0, medianWidth));
        syncMedianFromMarkings();
        if (road != null && draft.includeMedian()) {
            road.setMedianWidth(draft.medianWidth());
        }
        notifyChanged();
    }

    public void setMedianHeight(int medianHeight) {
        draft.setMedianHeight(medianHeight);
        if (road != null) {
            road.setMedianHeight(draft.medianHeight());
        }
        notifyChanged();
    }

    public void setLaneDividers(boolean laneDividers) {
        draft.setLaneDividers(laneDividers);
        if (road != null) {
            road.setLaneDividers(laneDividers);
            syncRoadCarriagewayWidth();
        }
        syncMedianFromMarkings();
        notifyChanged();
    }

    public void setCenterLineStyle(CenterLineStyle centerLineStyle) {
        draft.setCenterLineStyle(centerLineStyle);
        // 切换占格样式时给虚实一个符合习惯的默认；用户仍可用「实线」复选框改。
        if (centerLineStyle == CenterLineStyle.DOUBLE_SOLID) {
            draft.setCenterLineSolid(true);
        } else if (centerLineStyle == CenterLineStyle.SINGLE_DASHED) {
            draft.setCenterLineSolid(false);
        }
        if (road != null) {
            road.setCenterLineStyle(centerLineStyle);
            if (centerLineStyle == CenterLineStyle.DOUBLE_SOLID
                    || centerLineStyle == CenterLineStyle.SINGLE_DASHED) {
                road.setCenterLineSolid(draft.centerLineSolid());
            }
            syncRoadCarriagewayWidth();
        }
        syncMedianFromMarkings();
        notifyChanged();
    }

    public void setCenterLineSolid(boolean centerLineSolid) {
        draft.setCenterLineSolid(centerLineSolid);
        if (road != null) {
            road.setCenterLineSolid(centerLineSolid);
        }
        notifyChanged();
    }

    public void setMarkingMaterial(String markingMaterial) {
        String safe = sanitizeStoredMaterial(markingMaterial, MaterialRole.MARKING);
        draft.setMarkingMaterial(safe);
        if (road != null) {
            road.setMarkingMaterial(safe);
        }
        notifyChanged();
    }

    void setInheritedStationLighting(RoadLampPlacement placement) {
        inheritedStationLighting = placement;
    }

    void setInheritRoadLighting(boolean inheritRoadLighting) {
        this.inheritRoadLighting = inheritRoadLighting;
    }

    boolean inheritRoadLighting() {
        return inheritRoadLighting;
    }

    RoadLampPlacement inheritedStationLighting() {
        return inheritedStationLighting;
    }

    boolean hasStructuredRoadLighting() {
        return road != null && road.getCrossSection().getStreetFurniture().getRoadLampPlacement() != null;
    }

    public void setStreetlightSpacing(int streetlightSpacing) {
        draft.setStreetlightSpacing(streetlightSpacing);
        if (road != null) {
            road.setStreetlightSpacing(streetlightSpacing);
        }
        notifyChanged();
    }

    public void setMaxSlope(float maxSlope) {
        draft.setMaxSlope(maxSlope);
        if (road != null) {
            road.setMaxSlope(maxSlope);
        }
        notifyChanged();
    }

    public void afterWidthField() {
        if (road == null || config == null) {
            return;
        }
        hooks.afterField(
            "road_width",
            road.getWidth() == null
                && !road.getCrossSection().getCarriageway().hasConfiguredDefaultLaneWidth()
                && !road.getCrossSection().getCarriageway().hasExplicitLaneWidths(),
            PlotI18n.tr("plugin.road.inherit_default_int", config.getRoadWidth()),
            () -> resetToInherit(() -> {
                road.setWidth(null);
                road.getCrossSection().getCarriageway().setDefaultLaneWidth(null);
                road.getCrossSection().getCarriageway().clearExplicitLaneWidths();
            }));
    }

    public void afterLaneCountField() {
        if (road == null || config == null) {
            return;
        }
        hooks.afterField(
            "road_lane_count",
            road.getLaneCount() == null,
            PlotI18n.tr("plugin.road.inherit_default_int", config.getLaneCount()),
            () -> resetToInherit(() -> {
                road.getCrossSection().getCarriageway().setLaneCount(null);
                road.getCrossSection().getCarriageway().setLanes(java.util.List.of());
            }));
    }

    public void afterMaterialField() {
        if (road == null || config == null) {
            return;
        }
        String inheritedMaterial = config.getSelectedMaterial() != null
            ? config.getSelectedMaterial().getPrimaryMaterial()
            : "";
        hooks.afterMaterialFieldInline(
            "road_material",
            road.getMaterial() == null,
            PlotI18n.tr("plugin.road.inherit_default_material", inheritedMaterial),
            () -> resetToInherit(
                () -> road.getCrossSection().getCarriageway().setMaterial((MaterialMix) null)));
    }

    public void afterSidewalkMaterialField() {
        if (road == null || config == null || !road.getEffectiveIncludeSidewalk(config)) {
            return;
        }
        hooks.afterMaterialFieldInline(
            "road_sidewalk_material",
            road.getSidewalkMaterial() == null,
            PlotI18n.tr("plugin.road.inherit_default_material", config.getSelectedSidewalkMaterial()),
            () -> resetToInherit(() -> road.setSidewalkMaterial(null)));
    }

    public void afterFillSlopeMaterialField() {
        if (road == null || config == null || !road.getEffectiveIncludeSlopeBatter(config)) {
            return;
        }
        hooks.afterMaterialFieldInline(
            "road_fill_slope_material",
            road.getFillSlopeMaterial() == null,
            PlotI18n.tr("plugin.road.inherit_default_material", config.getFillSlopeMaterial()),
            () -> resetToInherit(() -> road.setFillSlopeMaterial(null)));
    }

    public void afterCutSlopeMaterialField() {
        if (road == null || config == null || !road.getEffectiveIncludeSlopeBatter(config)) {
            return;
        }
        hooks.afterMaterialFieldInline(
            "road_cut_slope_material",
            road.getCutSlopeMaterial() == null,
            PlotI18n.tr("plugin.road.inherit_default_material", config.getCutSlopeMaterial()),
            () -> resetToInherit(() -> road.setCutSlopeMaterial(null)));
    }

    public void afterMarkingMaterialField() {
        if (road == null || config == null) {
            return;
        }
        hooks.afterMaterialFieldInline(
            "road_marking_material",
            road.getMarkingMaterial() == null,
            PlotI18n.tr("plugin.road.inherit_default_material", config.getMarkingMaterial()),
            () -> resetToInherit(() -> road.setMarkingMaterial(null)));
    }

    public void afterLaneDividersField() {
        if (road == null || config == null) {
            return;
        }
        hooks.afterField(
            "road_lane_dividers",
            road.getLaneDividers() == null,
            PlotI18n.tr(config.isLaneDividers()
                ? "plugin.road.inherit_default_enabled"
                : "plugin.road.inherit_default_disabled"),
            () -> resetToInherit(() -> road.setLaneDividers(null)));
    }

    public void afterCenterLineField() {
        if (road == null || config == null) {
            return;
        }
        String inheritedLabel = PlotI18n.tr(switch (config.getCenterLineStyle()) {
            case SINGLE_DASHED -> "plugin.road.center_line.single_dashed";
            case DOUBLE_SOLID -> "plugin.road.center_line.double_solid";
            case RAIL -> "plugin.road.center_line.rail";
            default -> "plugin.road.center_line.none";
        });
        hooks.afterField(
            "road_center_line",
            road.getCenterLineStyle() == null,
            PlotI18n.tr("plugin.road.inherit_default_center_line", inheritedLabel),
            () -> resetToInherit(() -> road.setCenterLineStyle(null)));
    }

    public void afterBikeLaneWidthField() {
        if (road == null || config == null || !road.getEffectiveIncludeBikeLane(config)) {
            return;
        }
        hooks.afterField(
            "road_bike_lane_width",
            road.getBikeLaneWidth() == null,
            PlotI18n.tr("plugin.road.inherit_default_int", config.getBikeLaneWidth()),
            () -> resetToInherit(() -> road.setBikeLaneWidth(null)));
    }

    public void afterShoulderIncludeField() {
        if (road == null || config == null) {
            return;
        }
        hooks.afterField(
            "road_shoulder",
            road.getIncludeShoulder() == null,
            PlotI18n.tr(config.isIncludeShoulder()
                ? "plugin.road.inherit_default_enabled"
                : "plugin.road.inherit_default_disabled"),
            () -> resetToInherit(() -> road.setIncludeShoulder(null)));
    }

    public void afterShoulderWidthField() {
        if (road == null || config == null || !road.getEffectiveIncludeShoulder(config)) {
            return;
        }
        hooks.afterField(
            "road_shoulder_width",
            road.getShoulderWidth() == null,
            PlotI18n.tr("plugin.road.inherit_default_int", config.getShoulderWidth()),
            () -> resetToInherit(() -> road.setShoulderWidth(null)));
    }

    public void afterSlopeEnabledField() {
        if (road == null || config == null) {
            return;
        }
        String inheritLabel = switch (config.getRoadsideEdgeMode()) {
            case SLOPE_BATTER -> PlotI18n.tr("plugin.road.roadside_edge.slope_batter");
            case RETAINING_WALL -> PlotI18n.tr("plugin.road.roadside_edge.retaining_wall");
            case NONE -> PlotI18n.tr("plugin.road.roadside_edge.none");
        };
        hooks.afterField(
            "road_slope_enabled",
            road.getRoadsideEdgeMode() == null,
            PlotI18n.tr("plugin.road.inherit_default_batter", inheritLabel),
            () -> resetToInherit(() -> road.setRoadsideEdgeMode(null)));
    }

    public void afterFillSlopeField() {
        if (road == null || config == null || !road.getEffectiveIncludeSlopeBatter(config)) {
            return;
        }
        hooks.afterField(
            "road_fill_slope",
            road.getFillSlopeRatio() == null,
            PlotI18n.tr(
                "plugin.road.inherit_default_batter",
                SlopeFormatUtils.formatRatio(config.getFillSlopeRatio())),
            () -> resetToInherit(() -> road.setFillSlopeRatio(null)));
    }

    public void afterCutSlopeField() {
        if (road == null || config == null || !road.getEffectiveIncludeSlopeBatter(config)) {
            return;
        }
        hooks.afterField(
            "road_cut_slope",
            road.getCutSlopeRatio() == null,
            PlotI18n.tr(
                "plugin.road.inherit_default_batter",
                SlopeFormatUtils.formatRatio(config.getCutSlopeRatio())),
            () -> resetToInherit(() -> road.setCutSlopeRatio(null)));
    }

    public void afterBikeLaneIncludeField() {
        if (road == null || config == null) {
            return;
        }
        hooks.afterField(
            "road_bike_lane",
            road.getIncludeBikeLane() == null,
            PlotI18n.tr(config.isIncludeBikeLane()
                ? "plugin.road.inherit_default_enabled"
                : "plugin.road.inherit_default_disabled"),
            () -> resetToInherit(() -> road.setIncludeBikeLane(null)));
    }

    public void afterSidewalkIncludeField() {
        if (road == null || config == null) {
            return;
        }
        hooks.afterField(
            "road_sidewalk",
            road.getIncludeSidewalk() == null,
            PlotI18n.tr(config.isIncludeSidewalk()
                ? "plugin.road.inherit_default_enabled"
                : "plugin.road.inherit_default_disabled"),
            () -> resetToInherit(() -> road.setIncludeSidewalk(null)));
    }

    public void afterSidewalkWidthField() {
        if (road == null || config == null || !road.getEffectiveIncludeSidewalk(config)) {
            return;
        }
        hooks.afterField(
            "road_sidewalk_width",
            road.getSidewalkWidth() == null,
            PlotI18n.tr("plugin.road.inherit_default_int", config.getSidewalkWidth()),
            () -> resetToInherit(() -> road.setSidewalkWidth(null)));
    }

    public void afterMedianIncludeField() {
        if (road == null || config == null) {
            return;
        }
        hooks.afterField(
            "road_median",
            road.getIncludeMedian() == null,
            PlotI18n.tr(config.isIncludeMedian()
                ? "plugin.road.inherit_default_enabled"
                : "plugin.road.inherit_default_disabled"),
            () -> resetToInherit(() -> road.setIncludeMedian(null)));
    }

    public void afterMedianHeightField() {
        if (road == null || config == null || !isMedianEffectivelyEnabled()) {
            return;
        }
        hooks.afterField(
            "road_median_height",
            road.getMedianHeight() == null,
            PlotI18n.tr("plugin.road.inherit_default_int", config.getMedianHeight()),
            () -> resetToInherit(() -> road.setMedianHeight(null)));
    }

    private boolean isMedianEffectivelyEnabled() {
        if (Boolean.TRUE.equals(road.getIncludeMedian())) {
            return true;
        }
        return road.getIncludeMedian() == null && config.isIncludeMedian();
    }

    public void afterMaxSlopeField() {
        if (road == null || config == null) {
            return;
        }
        hooks.afterField(
            "road_max_slope",
            road.getMaxSlope() == null,
            PlotI18n.tr(
                "plugin.road.inherit_default_percent",
                SlopeFormatUtils.formatPercent(config.getMaxSlope())),
            () -> resetToInherit(() -> road.setMaxSlope(null)));
    }

    public void afterStreetlightField() {
        if (road == null || config == null) {
            return;
        }
        hooks.afterField(
            "road_streetlight",
            road.getStreetlightSpacing() == null,
            config.getStreetlightSpacing() > 0
                ? PlotI18n.tr("plugin.road.inherit_default_int", config.getStreetlightSpacing())
                : PlotI18n.tr("plugin.road.inherit_default_disabled"),
            () -> resetToInherit(() -> road.setStreetlightSpacing(null)));
    }

    /** 清除道路覆盖后，把 draft 重新灌成继承后的有效值，保证同帧 UI/预览立刻变化。 */
    private void resetToInherit(Runnable clearRoadOverride) {
        if (clearRoadOverride != null) {
            clearRoadOverride.run();
        }
        if (road != null && config != null) {
            draft.replaceFrom(CrossSectionDraft.fromRoad(road, config));
        }
        notifyChanged();
    }

    private String sanitizeStoredMaterial(String material, MaterialRole role) {
        if (material == null || material.isBlank()) {
            return material;
        }
        return RoadConstructionMaterialPolicy.resolveStored(material, role, this::noteMaterialReplacement);
    }

    private void noteMaterialReplacement(String requested, String resolved) {
        if (requested != null && resolved != null && !requested.equals(resolved)) {
            lastMaterialWarning = PlotI18n.tr("plugin.road.material_gravity_unsafe_replaced", requested, resolved);
        }
    }

    /** 按中央标线/中心缝分隔派生隔离带宽度；无处可坐则关闭。 */
    private void syncMedianFromMarkings() {
        lastGeometryWarning = null;
        CenterLineStyle style = draft.centerLineStyle() != null
            ? draft.centerLineStyle()
            : CenterLineStyle.NONE;
        int derived = CrossSectionGeometryRules.derivedMedianWidth(
            style, draft.laneDividers(), draft.laneCount());
        if (derived <= 0) {
            if (draft.includeMedian()) {
                draft.setIncludeMedian(false);
                draft.setMedianWidth(0);
                if (road != null) {
                    road.setIncludeMedian(false);
                }
                lastGeometryWarning = PlotI18n.tr("plugin.road.median_requires_marking");
            }
            return;
        }
        if (draft.includeMedian()) {
            draft.setMedianWidth(derived);
            if (road != null) {
                road.setMedianWidth(derived);
            }
        }
    }

    private void syncRoadCarriagewayWidth() {
        if (road == null) {
            return;
        }
        CenterLineStyle style = draft.centerLineStyle() != null
            ? draft.centerLineStyle()
            : CenterLineStyle.NONE;
        road.getCrossSection().getCarriageway().syncDerivedWidth(style, draft.laneDividers(), 0);
        syncMedianFromMarkings();
    }

    private void notifyChanged() {
        if (onChanged != null) {
            onChanged.run();
        }
    }

    private static final class DraftHistoryHooks implements CrossSectionDraftFieldHooks {
        private final Runnable onHistory;

        private DraftHistoryHooks(Runnable onHistory) {
            this.onHistory = onHistory;
        }

        @Override
        public void onItemActivated() {
            if (onHistory != null) {
                onHistory.run();
            }
        }

        @Override
        public boolean pushHistoryOnPicker() {
            return onHistory != null;
        }

        @Override
        public Runnable pickerHistoryHook() {
            return onHistory;
        }
    }

    private static final class RoadFieldHooks implements CrossSectionDraftFieldHooks {
        private final Runnable onHistory;

        private RoadFieldHooks(Runnable onHistory) {
            this.onHistory = onHistory;
        }

        @Override
        public void onItemActivated() {
            if (onHistory != null) {
                onHistory.run();
            }
        }

        @Override
        public boolean pushHistoryOnPicker() {
            return onHistory != null;
        }

        @Override
        public Runnable pickerHistoryHook() {
            return onHistory;
        }

        @Override
        public void afterField(String fieldId, boolean inherited, String inheritLabel, Runnable reset) {
            RoadUiWidgets.renderOverrideFooter(
                inherited,
                inheritLabel,
                fieldId,
                withHistory(reset));
        }

        @Override
        public void afterMaterialFieldInline(String fieldId, boolean inherited, String inheritLabel, Runnable reset) {
            RoadUiWidgets.renderInlineOverrideReset(
                inherited,
                inheritLabel,
                fieldId,
                withHistory(reset));
        }

        private Runnable withHistory(Runnable action) {
            return () -> {
                if (onHistory != null) {
                    onHistory.run();
                }
                action.run();
            };
        }
    }
}
