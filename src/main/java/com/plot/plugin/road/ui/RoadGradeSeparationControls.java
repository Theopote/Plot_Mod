package com.plot.plugin.road.ui;

import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.AutoGradeSeparationRecommendation;
import com.plot.plugin.road.AutoGradeSeparationRecommendationCache;
import com.plot.plugin.road.RoadEdgeListHelper;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.RoadParameterLimits;
import com.plot.plugin.road.crossing.CrossingGradeClassifier;
import com.plot.plugin.road.crossing.CrossingType;
import com.plot.plugin.road.crossing.GradeSeparationClearance;
import com.plot.plugin.road.crossing.RoadCrossing;
import com.plot.plugin.road.crossing.RoadStackCrossing;
import com.plot.plugin.road.graph.RoadGraphQueries;
import com.plot.plugin.road.manager.RoadChangeKind;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.profile.edit.ProfileEditorWindowSession;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImGui;
import imgui.type.ImInt;

import java.util.ArrayList;
import java.util.List;

/** 立体交叉 / 高程关系编辑（注册表 Crossing 为主，拓扑节点为兼容入口）。 */
public final class RoadGradeSeparationControls {

    public enum Layout {
        BLOCK,
        INLINE,
        PROFILE
    }

    private final RoadUiContext ctx;
    private final AutoGradeSeparationRecommendationCache autoGradeSeparationCache =
        new AutoGradeSeparationRecommendationCache();
    private ProfileEditorWindowSession deferredSession;

    public RoadGradeSeparationControls(RoadUiContext ctx) {
        this.ctx = ctx;
    }

    /**
     * 编辑 {@link RoadCrossing} 注册表中的交叉关系。
     *
     * @return true if grade separation or clearance changed
     */
    public boolean renderCrossing(
            RoadCrossing crossing,
            RoadNetwork network,
            RoadSystemConfig config,
            Layout layout) {
        return renderCrossing(crossing, network, config, layout, null);
    }

    public boolean renderCrossing(
            RoadCrossing crossing,
            RoadNetwork network,
            RoadSystemConfig config,
            Layout layout,
            ProfileEditorWindowSession windowSession) {
        return renderCrossing(crossing, network, config, layout, windowSession, null);
    }

    public boolean renderCrossing(
            RoadCrossing crossing,
            RoadNetwork network,
            RoadSystemConfig config,
            Layout layout,
            ProfileEditorWindowSession windowSession,
            String profileContextRoadId) {
        if (crossing == null || network == null || config == null) {
            return false;
        }
        deferredSession = windowSession;
        List<String> roadIds = List.of(crossing.roadAId(), crossing.roadBId());

        ImGui.pushID(crossing.id());
        boolean changed = false;

        changed |= renderCrossingTypeForRegistry(crossing, network, config, layout);
        if (crossing.type() == CrossingType.GRADE_SEPARATED) {
            changed |= renderPassModeForRegistry(
                crossing, network, config, roadIds, layout, profileContextRoadId);
            changed |= renderClearanceSliderForRegistry(crossing, network, config, layout == Layout.INLINE);
            if (layout != Layout.PROFILE) {
                renderRecommendationForRegistry(crossing, network, config);
            }
        } else if (layout != Layout.PROFILE) {
            changed |= renderAtGradeProfileHint(crossing, network, config);
        }

        if (layout != Layout.PROFILE
                && crossing.sharedElevation() != null
                && crossing.type() == CrossingType.GRADE_SEPARATED) {
            RoadUiWidgets.textWrappedColored(
                PluginUiColors.STATUS_INFO,
                PlotI18n.tr("plugin.road.grade_separation_manual_override"));
        }
        ImGui.popID();
        deferredSession = null;
        if (changed) {
            ctx.requestOverlayRefresh();
        }
        return changed;
    }

    /**
     * 单条道路自交：平交共用一个标高平面，立交指定哪一段上跨及净高。
     */
    public boolean renderStackCrossing(
            RoadStackCrossing stack,
            RoadNetwork network,
            RoadSystemConfig config,
            Layout layout) {
        return renderStackCrossing(stack, network, config, layout, null);
    }

    public boolean renderStackCrossing(
            RoadStackCrossing stack,
            RoadNetwork network,
            RoadSystemConfig config,
            Layout layout,
            ProfileEditorWindowSession windowSession) {
        if (stack == null || network == null || config == null) {
            return false;
        }
        deferredSession = windowSession;
        ImGui.pushID(stack.id());
        boolean changed = false;
        changed |= renderCrossingTypeForStack(stack, network, config, layout);
        RoadStackCrossing current = network.getStackCrossing(stack.id());
        if (current != null && current.isGradeSeparated()) {
            changed |= renderPassModeForStack(current, network, config, layout);
            changed |= renderClearanceSliderForStack(current, network, config, layout == Layout.INLINE);
        } else if (current != null) {
            changed |= renderAtGradeProfileHintForStack(current, network, config);
        }

        ImGui.popID();
        deferredSession = null;
        if (changed) {
            ctx.requestOverlayRefresh();
        }
        return changed;
    }

    /**
     * 显式拓扑节点（旧 junction / Connect）上的立交编辑。
     */
    public boolean renderLegacyJunction(
            RoadNode node,
            RoadNetwork network,
            RoadSystemConfig config,
            Layout layout) {
        return renderLegacyJunction(node, network, config, layout, null);
    }

    public boolean renderLegacyJunction(
            RoadNode node,
            RoadNetwork network,
            RoadSystemConfig config,
            Layout layout,
            ProfileEditorWindowSession windowSession) {
        return renderLegacyJunction(node, network, config, layout, windowSession, null);
    }

    public boolean renderLegacyJunction(
            RoadNode node,
            RoadNetwork network,
            RoadSystemConfig config,
            Layout layout,
            ProfileEditorWindowSession windowSession,
            String profileContextRoadId) {
        if (node == null || network == null || config == null) {
            return false;
        }
        deferredSession = windowSession;
        List<String> roadIds = new ArrayList<>(network.getDistinctRoadIdsAtNode(node.getId()));
        boolean profileGradeSepEdit = layout == Layout.PROFILE
            && node.isGradeSeparated()
            && roadIds.size() == 2;
        if (!RoadGraphQueries.isSimpleCrossing(node, network) && !profileGradeSepEdit) {
            if (layout == Layout.PROFILE) {
                RoadUiWidgets.textWrappedColored(
                    PluginUiColors.HINT_GRAY,
                    PlotI18n.tr("plugin.road.path.complex_grade_separation_hint"));
            }
            return false;
        }
        if (roadIds.size() != 2) {
            return false;
        }

        ImGui.pushID(node.getId());
        boolean changed = false;

        changed |= renderCrossingTypeForNode(node, network, config, layout);
        if (node.isGradeSeparated()) {
            changed |= renderPassModeForNode(
                node, network, config, roadIds, layout, profileContextRoadId);
            changed |= renderClearanceSliderForNode(node, network, config, layout == Layout.INLINE);
            if (layout != Layout.PROFILE) {
                renderRecommendationForNode(node, network, config);
            }
        } else if (layout != Layout.PROFILE && roadIds.size() == 2) {
            changed |= renderAtGradeProfileHintForNode(node, network, config, roadIds);
        }

        if (layout != Layout.PROFILE
                && node.getManualElevation() != null
                && node.isGradeSeparated()) {
            RoadUiWidgets.textWrappedColored(
                PluginUiColors.STATUS_INFO,
                PlotI18n.tr("plugin.road.grade_separation_manual_override"));
        }
        ImGui.popID();
        deferredSession = null;
        if (changed) {
            ctx.requestOverlayRefresh();
        }
        return changed;
    }

    private boolean renderAtGradeProfileHint(
            RoadCrossing crossing,
            RoadNetwork network,
            RoadSystemConfig config) {
        if (!CrossingGradeClassifier.profileSuggestsGradeSeparation(
                network,
                crossing.roadAId(),
                crossing.stationA(),
                crossing.roadBId(),
                crossing.stationB(), config)) {
            return false;
        }
        RoadUiWidgets.textWrappedColored(
            PluginUiColors.WARNING_LIGHT,
            PlotI18n.tr("plugin.road.crossing_at_grade_profile_suggests_grade_sep"));
        if (ImGui.button(PlotI18n.tr("plugin.road.crossing_apply_detected_grade_sep") + "##at_grade_apply")) {
            applyGradeSeparatedAuto(crossing, network, config);
            return true;
        }
        return false;
    }

    private boolean renderAtGradeProfileHintForNode(
            RoadNode node,
            RoadNetwork network,
            RoadSystemConfig config,
            List<String> roadIds) {
        if (roadIds.size() != 2) {
            return false;
        }
        double stationA = resolveNodeStationOnRoad(network, node, roadIds.get(0));
        double stationB = resolveNodeStationOnRoad(network, node, roadIds.get(1));
        if (!CrossingGradeClassifier.profileSuggestsGradeSeparation(
                network, roadIds.get(0), stationA, roadIds.get(1), stationB, config)) {
            return false;
        }
        RoadUiWidgets.textWrappedColored(
            PluginUiColors.WARNING_LIGHT,
            PlotI18n.tr("plugin.road.crossing_at_grade_profile_suggests_grade_sep"));
        if (ImGui.button(PlotI18n.tr("plugin.road.crossing_apply_detected_grade_sep") + "##node_at_grade_apply")) {
            applyGradeSeparatedAuto(node, network, config);
            return true;
        }
        return false;
    }

    private boolean renderAtGradeProfileHintForStack(
            RoadStackCrossing stack,
            RoadNetwork network,
            RoadSystemConfig config) {
        RoadStackCrossing classified = CrossingGradeClassifier.classifyStack(
            network, stack.roadId(), stack.stationA(), stack.stationB(), stack.position(), config);
        if (stack.type() != CrossingType.AT_GRADE
                || classified.type() != CrossingType.GRADE_SEPARATED) {
            return false;
        }
        RoadUiWidgets.textWrappedColored(
            PluginUiColors.WARNING_LIGHT,
            PlotI18n.tr("plugin.road.crossing_at_grade_profile_suggests_grade_sep"));
        if (ImGui.button(PlotI18n.tr("plugin.road.crossing_apply_detected_grade_sep") + "##stack_at_grade_apply")) {
            applyStackGradeSeparated(
                stack,
                network,
                config,
                classified.resolvedLowerStation(),
                classified.resolvedUpperStation());
            return true;
        }
        return false;
    }

    private static double resolveNodeStationOnRoad(RoadNetwork network, RoadNode node, String roadId) {
        com.plot.plugin.road.model.Road road = network.getRoad(roadId);
        if (road == null || node == null) {
            return 0.0;
        }
        for (com.plot.plugin.road.station.OrientedRoadSegment segment
                : com.plot.plugin.road.station.RoadStationing.orientedSegments(network, road)) {
            java.util.OptionalDouble station = segment.roadStationAtNode(node.getId());
            if (station.isPresent()) {
                return station.getAsDouble();
            }
        }
        return 0.0;
    }

    private boolean renderCrossingTypeForRegistry(
            RoadCrossing crossing,
            RoadNetwork network,
            RoadSystemConfig config,
            Layout layout) {
        if (layout == Layout.BLOCK) {
            ImGui.text(PlotI18n.tr("plugin.road.crossing_type"));
        }
        boolean atGrade = crossing.type() == CrossingType.AT_GRADE;
        if (ImGui.radioButton(PlotI18n.tr("plugin.road.crossing_type_at_grade") + "##at_grade", atGrade)) {
            if (!atGrade) {
                applyAtGrade(crossing, network);
                return true;
            }
        }
        ImGui.sameLine();
        if (ImGui.radioButton(
                PlotI18n.tr("plugin.road.crossing_type_grade_separated") + "##grade_sep", !atGrade)) {
            if (atGrade) {
                applyGradeSeparatedAuto(crossing, network, config);
                return true;
            }
        }
        return false;
    }

    private boolean renderCrossingTypeForNode(
            RoadNode node,
            RoadNetwork network,
            RoadSystemConfig config,
            Layout layout) {
        if (layout == Layout.BLOCK) {
            ImGui.text(PlotI18n.tr("plugin.road.crossing_type"));
        }
        boolean atGrade = !node.isGradeSeparated();
        if (ImGui.radioButton(PlotI18n.tr("plugin.road.crossing_type_at_grade") + "##at_grade", atGrade)) {
            if (!atGrade) {
                applyAtGrade(node, network);
                return true;
            }
        }
        ImGui.sameLine();
        if (ImGui.radioButton(
                PlotI18n.tr("plugin.road.crossing_type_grade_separated") + "##grade_sep", !atGrade)) {
            if (atGrade) {
                applyGradeSeparatedAuto(node, network, config);
                return true;
            }
        }
        return false;
    }

    private boolean renderPassModeForRegistry(
            RoadCrossing crossing,
            RoadNetwork network,
            RoadSystemConfig config,
            List<String> roadIds,
            Layout layout,
            String profileContextRoadId) {
        if (layout == Layout.PROFILE
                && profileContextRoadId != null
                && roadIds.size() == 2
                && roadIds.contains(profileContextRoadId)) {
            return renderProfileVerticalOrder(
                profileContextRoadId,
                roadIds,
                network,
                crossing.elevatedRoadId(),
                index -> applyPassModeSelection(crossing, network, config, roadIds, index));
        }
        String[] labels = buildPassModeLabels(roadIds, network);
        int currentIndex = passModeIndex(crossing.elevatedRoadId(), roadIds);
        if (layout == Layout.INLINE) {
            ImGui.sameLine();
        }
        ImInt index = new ImInt(currentIndex);
        if (ImGui.combo(PlotI18n.tr("plugin.road.crossing_pass_mode") + "##pass_mode", index, labels)) {
            applyPassModeSelection(crossing, network, config, roadIds, index.get());
            return true;
        }
        return false;
    }

    private boolean renderPassModeForNode(
            RoadNode node,
            RoadNetwork network,
            RoadSystemConfig config,
            List<String> roadIds,
            Layout layout,
            String profileContextRoadId) {
        if (layout == Layout.PROFILE
                && profileContextRoadId != null
                && roadIds.size() == 2
                && roadIds.contains(profileContextRoadId)) {
            return renderProfileVerticalOrder(
                profileContextRoadId,
                roadIds,
                network,
                node.getElevatedRoadId(),
                index -> applyPassModeSelection(node, network, config, roadIds, index));
        }
        String[] labels = buildPassModeLabels(roadIds, network);
        int currentIndex = passModeIndex(node.getElevatedRoadId(), roadIds);
        if (layout == Layout.INLINE) {
            ImGui.sameLine();
        }
        ImInt index = new ImInt(currentIndex);
        if (ImGui.combo(PlotI18n.tr("plugin.road.crossing_pass_mode") + "##pass_mode", index, labels)) {
            applyPassModeSelection(node, network, config, roadIds, index.get());
            return true;
        }
        return false;
    }

    private interface PassModeIndexApplier {
        void apply(int index);
    }

    private boolean renderProfileVerticalOrder(
            String currentRoadId,
            List<String> roadIds,
            RoadNetwork network,
            String elevatedRoadId,
            PassModeIndexApplier applyIndex) {
        String otherRoadId = currentRoadId.equals(roadIds.get(0)) ? roadIds.get(1) : roadIds.get(0);
        boolean auto = elevatedRoadId == null || elevatedRoadId.isBlank();
        boolean currentAbove = currentRoadId.equals(elevatedRoadId);
        boolean otherAbove = otherRoadId.equals(elevatedRoadId);

        if (ImGui.radioButton(
                PlotI18n.tr("plugin.road.profile_current_road_above") + "##profile_current_above",
                currentAbove)) {
            if (!currentAbove) {
                applyIndex.apply(roadIds.indexOf(currentRoadId) + 1);
                return true;
            }
        }
        ImGui.sameLine();
        if (ImGui.radioButton(
                PlotI18n.tr(
                    "plugin.road.profile_other_road_above",
                    formatRoadLabel(network, otherRoadId)) + "##profile_other_above",
                otherAbove)) {
            if (!otherAbove) {
                applyIndex.apply(roadIds.indexOf(otherRoadId) + 1);
                return true;
            }
        }
        ImGui.sameLine();
        if (ImGui.radioButton(
                PlotI18n.tr("plugin.road.crossing_pass_auto") + "##profile_auto_above",
                auto)) {
            if (!auto) {
                applyIndex.apply(0);
                return true;
            }
        }
        return false;
    }

    private void renderRecommendationForRegistry(
            RoadCrossing crossing,
            RoadNetwork network,
            RoadSystemConfig config) {
        AutoGradeSeparationRecommendation recommendation = autoGradeSeparationCache.resolveForCrossing(
            crossing,
            network,
            config,
            ctx.host(),
            ctx.networkManager().getNetworkRevision(),
            config.generationInputsFingerprint(),
            AutoGradeSeparationRecommendationCache.worldVersion(
                RoadNetworkGenerator.getClientWorld(),
                ctx.previewManager().getTerrainRevision()));
        renderRecommendationBody(recommendation, crossing.elevatedRoadId(), network, () ->
            applyLockedElevatedRoad(crossing, network, config, recommendation.adoptSuggestedElevatedRoadId(
                crossing.elevatedRoadId())));
    }

    private void renderRecommendationForNode(
            RoadNode node,
            RoadNetwork network,
            RoadSystemConfig config) {
        renderEditedElevationContradictionWarning(node, network, config);
        AutoGradeSeparationRecommendation recommendation = autoGradeSeparationCache.resolve(
            node,
            network,
            config,
            ctx.host(),
            ctx.networkManager().getNetworkRevision(),
            config.generationInputsFingerprint(),
            AutoGradeSeparationRecommendationCache.worldVersion(
                RoadNetworkGenerator.getClientWorld(),
                ctx.previewManager().getTerrainRevision()));
        renderRecommendationBody(recommendation, node.getElevatedRoadId(), network, () ->
            applyLockedElevatedRoad(node, network, config, recommendation.adoptSuggestedElevatedRoadId(node)));
    }

    /**
     * 自相矛盾检测：若用户锁定了上跨道路，但其已编辑纵断面在该立交节点明显低于另一条路的编辑纵断面，
     * 直接给出醒目警告并提供一键修复按钮，避免等到生成施工方案才报端点高程冲突。
     */
    private void renderEditedElevationContradictionWarning(
            RoadNode node,
            RoadNetwork network,
            RoadSystemConfig config) {
        if (node == null || network == null || !node.isGradeSeparated()) {
            return;
        }
        String lockedElevated = node.getElevatedRoadId();
        if (lockedElevated == null || lockedElevated.isBlank()) {
            return;
        }
        Integer lockedY = null;
        String higherOtherRoadId = null;
        Integer higherOtherY = null;
        for (String edgeId : node.getConnectedEdgeIds()) {
            com.plot.plugin.road.model.RoadEdge edge = network.getEdge(edgeId);
            if (edge == null || edge.getRoadId() == null) {
                continue;
            }
            var designed = com.plot.plugin.road.pipeline.profile.VerticalAlignmentEndpointHeight
                .atNode(network, edge, node, config);
            if (designed.isEmpty()) {
                continue;
            }
            int y = designed.getAsInt();
            if (lockedElevated.equals(edge.getRoadId())) {
                lockedY = lockedY == null ? y : Math.min(lockedY, y);
            } else if (higherOtherY == null || y > higherOtherY) {
                higherOtherY = y;
                higherOtherRoadId = edge.getRoadId();
            }
        }
        if (lockedY != null && higherOtherY != null && higherOtherRoadId != null && lockedY < higherOtherY) {
            RoadUiWidgets.textWrappedColored(
                PluginUiColors.WARNING,
                "警告：当前指定上跨的「" + formatRoadLabel(network, lockedElevated)
                    + "」(Y=" + lockedY + ") 低于「" + formatRoadLabel(network, higherOtherRoadId)
                    + "」(Y=" + higherOtherY + ")，会导致纵断面高程冲突。");
            String suggested = higherOtherRoadId;
            if (ImGui.button("自动切换为「" + formatRoadLabel(network, suggested) + "」上跨##fix_gs_contradiction")) {
                applyLockedElevatedRoad(node, network, config, suggested);
            }
        }
    }

    private void renderRecommendationBody(
            AutoGradeSeparationRecommendation recommendation,
            String lockedElevatedRoadId,
            RoadNetwork network,
            Runnable adoptAction) {
        if (recommendation.hasRecommendation()) {
            String label = formatRoadLabel(network, recommendation.elevatedRoadId());
            if (recommendation.evaluation() != null && recommendation.evaluation().terrainAnalyzed()) {
                RoadUiWidgets.textWrappedColored(
                    PluginUiColors.STATUS_INFO,
                    PlotI18n.tr("plugin.road.crossing_recommendation_analyzed", label));
            } else {
                RoadUiWidgets.textWrappedColored(
                    PluginUiColors.HINT_GRAY,
                    PlotI18n.tr("plugin.road.crossing_recommendation_provisional", label));
            }
        } else if (lockedElevatedRoadId == null) {
            RoadUiWidgets.textWrappedColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.road.crossing_recommendation_pending"));
        }

        if (recommendation.warnsLockedChoice(lockedElevatedRoadId)) {
            RoadUiWidgets.textWrappedColored(
                PluginUiColors.WARNING,
                PlotI18n.tr("plugin.road.crossing_warning_steep"));
        }
        String adoptId = recommendation.adoptSuggestedElevatedRoadId(lockedElevatedRoadId);
        if (adoptId != null) {
            RoadUiWidgets.textWrappedColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr(
                    "plugin.road.crossing_recommendation_better",
                    formatRoadLabel(network, adoptId)));
            if (ImGui.button(PlotI18n.tr("plugin.road.crossing_adopt_recommendation") + "##adopt_rec")) {
                adoptAction.run();
            }
        }
    }

    private String[] buildPassModeLabels(List<String> roadIds, RoadNetwork network) {
        String[] labels = new String[roadIds.size() + 1];
        labels[0] = PlotI18n.tr("plugin.road.crossing_pass_auto");
        for (int i = 0; i < roadIds.size(); i++) {
            labels[i + 1] = PlotI18n.tr(
                "plugin.road.crossing_pass_locked_above",
                formatRoadLabel(network, roadIds.get(i)));
        }
        return labels;
    }

    private static int passModeIndex(String elevatedRoadId, List<String> roadIds) {
        if (elevatedRoadId == null || elevatedRoadId.isBlank()) {
            return 0;
        }
        int roadIndex = roadIds.indexOf(elevatedRoadId);
        return roadIndex >= 0 ? roadIndex + 1 : 0;
    }

    private void beginCrossingEdit(RoadCrossing crossing, RoadNetwork network) {
        if (deferredSession != null) {
            deferredSession.recordUndoPoint();
            deferredSession.markTouchedCrossing(crossing.id());
            markCrossingRoads(crossing, network);
            return;
        }
        ctx.networkManager().pushHistory(RoadChangeKind.JUNCTION);
    }

    private void beginNodeEdit(RoadNode node, RoadNetwork network) {
        if (deferredSession != null) {
            deferredSession.recordUndoPoint();
            deferredSession.markTouchedNode(node.getId());
            for (String roadId : network.getDistinctRoadIdsAtNode(node.getId())) {
                Road road = network.getRoad(roadId);
                if (road != null) {
                    deferredSession.markTouched(road);
                }
            }
            return;
        }
        ctx.networkManager().pushHistory(RoadChangeKind.JUNCTION);
    }

    private void markCrossingRoads(RoadCrossing crossing, RoadNetwork network) {
        if (deferredSession == null || crossing == null || network == null) {
            return;
        }
        Road roadA = network.getRoad(crossing.roadAId());
        Road roadB = network.getRoad(crossing.roadBId());
        if (roadA != null) {
            deferredSession.markTouched(roadA);
        }
        if (roadB != null) {
            deferredSession.markTouched(roadB);
        }
    }

    private void applyAtGrade(RoadCrossing crossing, RoadNetwork network) {
        beginCrossingEdit(crossing, network);
        network.setCrossingGradeSeparation(
            crossing.id(), CrossingType.AT_GRADE, null, null);
        network.setCrossingSharedElevation(crossing.id(), null);
    }

    private void applyAtGrade(RoadNode node, RoadNetwork network) {
        beginNodeEdit(node, network);
        network.setNodeGradeSeparation(node.getId(), false, null, null);
    }

    private void applyGradeSeparatedAuto(RoadCrossing crossing, RoadNetwork network, RoadSystemConfig config) {
        beginCrossingEdit(crossing, network);
        // 净空留 null：运行时按下穿道路隧道净高解析；仅保留用户已改过的显式值
        network.setCrossingGradeSeparation(
            crossing.id(), CrossingType.GRADE_SEPARATED, null, crossing.crossingClearance());
    }

    private void applyGradeSeparatedAuto(RoadNode node, RoadNetwork network, RoadSystemConfig config) {
        beginNodeEdit(node, network);
        network.setNodeGradeSeparation(node.getId(), true, null, node.getCrossingClearance());
    }

    private void applyPassModeSelection(
            RoadCrossing crossing,
            RoadNetwork network,
            RoadSystemConfig config,
            List<String> roadIds,
            int index) {
        beginCrossingEdit(crossing, network);
        Double clearance = crossing.crossingClearance();
        if (index == 0) {
            network.setCrossingGradeSeparation(
                crossing.id(), CrossingType.GRADE_SEPARATED, null, clearance);
        } else {
            network.setCrossingGradeSeparation(
                crossing.id(), CrossingType.GRADE_SEPARATED, roadIds.get(index - 1), clearance);
        }
    }

    private void applyPassModeSelection(
            RoadNode node,
            RoadNetwork network,
            RoadSystemConfig config,
            List<String> roadIds,
            int index) {
        beginNodeEdit(node, network);
        Double clearance = node.getCrossingClearance();
        if (index == 0) {
            network.setNodeGradeSeparation(node.getId(), true, null, clearance);
        } else {
            network.setNodeGradeSeparation(node.getId(), true, roadIds.get(index - 1), clearance);
        }
    }

    private void applyLockedElevatedRoad(
            RoadCrossing crossing,
            RoadNetwork network,
            RoadSystemConfig config,
            String elevatedRoadId) {
        if (elevatedRoadId == null) {
            return;
        }
        beginCrossingEdit(crossing, network);
        network.setCrossingGradeSeparation(
            crossing.id(), CrossingType.GRADE_SEPARATED, elevatedRoadId, crossing.crossingClearance());
    }

    private void applyLockedElevatedRoad(
            RoadNode node,
            RoadNetwork network,
            RoadSystemConfig config,
            String elevatedRoadId) {
        if (elevatedRoadId == null) {
            return;
        }
        beginNodeEdit(node, network);
        network.setNodeGradeSeparation(node.getId(), true, elevatedRoadId, node.getCrossingClearance());
    }

    private boolean renderClearanceSliderForRegistry(
            RoadCrossing crossing,
            RoadNetwork network,
            RoadSystemConfig config,
            boolean inline) {
        double minClearance = GradeSeparationClearance.forTwoRoadCrossing(
            null,
            network,
            crossing.elevatedRoadId(),
            crossing.roadAId(),
            crossing.roadBId(),
            config);
        double currentClearance = GradeSeparationClearance.forTwoRoadCrossing(
            crossing.crossingClearance(),
            network,
            crossing.elevatedRoadId(),
            crossing.roadAId(),
            crossing.roadBId(),
            config);
        int[] clearance = {(int) Math.round(currentClearance)};
        if (inline) {
            ImGui.sameLine();
        }
        boolean clearanceChanged = ImGui.sliderInt(
            PlotI18n.tr("plugin.road.crossing_clearance") + "##clearance",
            clearance,
            (int) Math.round(minClearance),
            RoadParameterLimits.MAX_CROSSING_CLEARANCE,
            "%d");
        if (ImGui.isItemActivated()) {
            beginCrossingEdit(crossing, network);
        }
        if (clearanceChanged) {
            network.setCrossingGradeSeparation(
                crossing.id(),
                CrossingType.GRADE_SEPARATED,
                crossing.elevatedRoadId(),
                (double) clearance[0]);
        }
        return clearanceChanged;
    }

    private boolean renderClearanceSliderForNode(
            RoadNode node,
            RoadNetwork network,
            RoadSystemConfig config,
            boolean inline) {
        double minClearance = GradeSeparationClearance.minimumForNode(
            node, network, node.getElevatedRoadId(), config);
        double currentClearance = GradeSeparationClearance.forNode(
            node.getCrossingClearance(),
            node,
            network,
            node.getElevatedRoadId(),
            config);
        int[] clearance = {(int) Math.round(currentClearance)};
        if (inline) {
            ImGui.sameLine();
        }
        boolean clearanceChanged = ImGui.sliderInt(
            PlotI18n.tr("plugin.road.crossing_clearance") + "##clearance",
            clearance,
            (int) Math.round(minClearance),
            RoadParameterLimits.MAX_CROSSING_CLEARANCE,
            "%d");
        if (ImGui.isItemActivated()) {
            beginNodeEdit(node, network);
        }
        if (clearanceChanged) {
            node.setCrossingClearance((double) clearance[0]);
        }
        return clearanceChanged;
    }

    private boolean renderCrossingTypeForStack(
            RoadStackCrossing stack,
            RoadNetwork network,
            RoadSystemConfig config,
            Layout layout) {
        if (layout != Layout.INLINE) {
            ImGui.text(PlotI18n.tr("plugin.road.crossing_type"));
        }
        boolean atGrade = stack.type() == CrossingType.AT_GRADE;
        if (ImGui.radioButton(PlotI18n.tr("plugin.road.crossing_type_at_grade") + "##at_grade", atGrade)) {
            if (!atGrade) {
                applyStackAtGrade(stack, network);
                return true;
            }
        }
        ImGui.sameLine();
        if (ImGui.radioButton(
                PlotI18n.tr("plugin.road.crossing_type_grade_separated") + "##grade_sep", !atGrade)) {
            if (atGrade) {
                applyStackGradeSeparated(stack, network, config, stack.stationA(), stack.stationB());
                return true;
            }
        }
        return false;
    }

    private boolean renderPassModeForStack(
            RoadStackCrossing stack,
            RoadNetwork network,
            RoadSystemConfig config,
            Layout layout) {
        String[] labels = {
            PlotI18n.tr("plugin.road.stack_pass_later_above", String.format("%.0f", stack.stationB())),
            PlotI18n.tr("plugin.road.stack_pass_earlier_above", String.format("%.0f", stack.stationA()))
        };
        int currentIndex = stack.resolvedUpperStation() <= stack.stationA() + 1e-6 ? 1 : 0;
        if (layout == Layout.INLINE) {
            ImGui.sameLine();
        }
        ImInt index = new ImInt(currentIndex);
        if (ImGui.combo(PlotI18n.tr("plugin.road.crossing_pass_mode") + "##stack_pass", index, labels)) {
            if (index.get() == 0) {
                applyStackGradeSeparated(stack, network, config, stack.stationA(), stack.stationB());
            } else {
                applyStackGradeSeparated(stack, network, config, stack.stationB(), stack.stationA());
            }
            return true;
        }
        return false;
    }

    private boolean renderClearanceSliderForStack(
            RoadStackCrossing stack,
            RoadNetwork network,
            RoadSystemConfig config,
            boolean inline) {
        Road stackRoad = network.getRoad(stack.roadId());
        double minClearance = GradeSeparationClearance.fromUnderpassRoad(stackRoad, config);
        double currentClearance = GradeSeparationClearance.resolve(
            stack.crossingClearance(), stackRoad, config);
        int[] clearance = {(int) Math.round(currentClearance)};
        if (inline) {
            ImGui.sameLine();
        }
        boolean clearanceChanged = ImGui.sliderInt(
            PlotI18n.tr("plugin.road.crossing_clearance") + "##clearance",
            clearance,
            (int) Math.round(minClearance),
            RoadParameterLimits.MAX_CROSSING_CLEARANCE,
            "%d");
        if (ImGui.isItemActivated()) {
            beginStackEdit(stack, network);
        }
        if (clearanceChanged) {
            network.setStackCrossingGradeSeparation(
                stack.id(),
                CrossingType.GRADE_SEPARATED,
                stack.resolvedLowerStation(),
                stack.resolvedUpperStation(),
                (double) clearance[0]);
        }
        return clearanceChanged;
    }

    private void beginStackEdit(RoadStackCrossing stack, RoadNetwork network) {
        if (deferredSession != null) {
            deferredSession.recordUndoPoint();
            deferredSession.markTouchedCrossing(stack.id());
            Road road = network.getRoad(stack.roadId());
            if (road != null) {
                deferredSession.markTouched(road);
            }
            return;
        }
        ctx.networkManager().pushHistory(RoadChangeKind.JUNCTION);
    }

    private void applyStackAtGrade(RoadStackCrossing stack, RoadNetwork network) {
        beginStackEdit(stack, network);
        network.setStackCrossingGradeSeparation(
            stack.id(), CrossingType.AT_GRADE, null, null, null);
        network.setStackCrossingSharedElevation(stack.id(), null);
    }

    private void applyStackGradeSeparated(
            RoadStackCrossing stack,
            RoadNetwork network,
            RoadSystemConfig config,
            double lowerStation,
            double upperStation) {
        beginStackEdit(stack, network);
        network.setStackCrossingGradeSeparation(
            stack.id(),
            CrossingType.GRADE_SEPARATED,
            lowerStation,
            upperStation,
            stack.crossingClearance());
    }

    private String formatRoadLabel(RoadNetwork network, String roadId) {
        Road road = network.getRoad(roadId);
        if (road != null) {
            return RoadEdgeListHelper.formatRoadLabel(network, road);
        }
        String shortId = roadId.length() > 6 ? roadId.substring(0, 6) : roadId;
        return PlotI18n.tr("plugin.road.road_label_fallback", shortId);
    }
}
