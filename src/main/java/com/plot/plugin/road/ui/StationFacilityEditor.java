package com.plot.plugin.road.ui;


import com.plot.ui.component.UIUtils;
import com.plot.api.world.ICoordinateService;
import com.plot.plugin.road.RoadMaterialUtils;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.facility.RoadFacilityKind;
import com.plot.plugin.road.model.facility.RoadFacilitySide;
import com.plot.plugin.road.model.facility.RoadStationFacilities;
import com.plot.plugin.road.model.facility.StationFacilityRun;
import com.plot.plugin.road.model.facility.StationFacilityResolver;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.station.ChainageDisplayContext;
import com.plot.plugin.road.station.RoadStationing;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiFocusedFlags;
import imgui.flag.ImGuiKey;
import imgui.flag.ImGuiMouseButton;
import imgui.flag.ImGuiSelectableFlags;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImInt;
import imgui.type.ImString;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 沿桩号附属设施区间：左轨列表 + 右详情；顶栏世界投影 scrub 与区间标记。
 */
public final class StationFacilityEditor {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/StationFacilityEditor");

    private static final float FACILITY_RAIL_WIDTH_FRACTION = 0.28f;
    private static final int MAX_MATERIAL_LENGTH = 128;
    private static final RoadFacilityKind[] KINDS = RoadFacilityKind.values();
    private static final RoadFacilitySide[] SIDES = RoadFacilitySide.values();

    private Road syncedRoad;
    private RoadStationFacilities syncedFacilities;
    private double validationLength = Double.POSITIVE_INFINITY;
    private final List<FacilityRunDraft> drafts = new ArrayList<>();
    private int selectedIndex = -1;
    /** 沿路浏览位置（画布/canonical 域）；拖滑条默认 scrub，Shift 时平移选中区间。 */
    private float playheadStation;
    /** Shift+拖平移区间时，本次拖动是否已压入撤销检查点。 */
    private boolean intervalDragCheckpointPushed;
    /** 详情滑块（start/end/height）是否已压入撤销检查点（避免单击不拖空压栈）。 */
    private boolean startSliderCheckpointPushed;
    private boolean endSliderCheckpointPushed;
    private boolean heightSliderCheckpointPushed;
    /** 仅在草稿实际变更时触发 applyDraftsIfChanged，避免静止帧深度比较。 */
    private boolean draftsDirty;

    private RoadNetwork lengthNetwork;
    private Road lengthRoad;
    private ICoordinateService lengthCoordinates;
    private float canvasLength;
    private float worldLength;
    private float cachedWorldPerCanvas = 1f;

    public void reset() {
        syncedRoad = null;
        syncedFacilities = null;
        drafts.clear();
        selectedIndex = -1;
        playheadStation = 0f;
        intervalDragCheckpointPushed = false;
        startSliderCheckpointPushed = false;
        endSliderCheckpointPushed = false;
        heightSliderCheckpointPushed = false;
        draftsDirty = false;
    }

    /** 撤销/重做后重新同步，尽量保留当前选中索引与游标位置。 */
    public void resyncPreservingSelection() {
        int prevSelected = selectedIndex;
        float prevPlayhead = playheadStation;
        syncedRoad = null;
        syncedFacilities = null;
        drafts.clear();
        draftsDirty = false;
        intervalDragCheckpointPushed = false;
        startSliderCheckpointPushed = false;
        endSliderCheckpointPushed = false;
        heightSliderCheckpointPushed = false;
        selectedIndex = prevSelected;
        playheadStation = prevPlayhead;
    }

    void markDraftsDirty() {
        draftsDirty = true;
    }

    boolean isDraftsDirty() {
        return draftsDirty;
    }

    public void render(
            RoadUiContext ctx,
            RoadNetwork network,
            Road road,
            ChainageDisplayContext chainageDisplay,
            Runnable onHistory) {
        if (road == null || network == null || ctx == null) {
            return;
        }

        if (!RoadStationing.isStationable(network, road)) {
            RoadUiWidgets.textWrappedColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.road.station_facility_requires_stationing"));
            return;
        }

        lengthNetwork = network;
        lengthRoad = road;
        lengthCoordinates = ctx.host() != null ? ctx.host().coordinates() : null;
        canvasLength = (float) RoadStationing.canonicalLength(network, road);
        worldLength = (float) RoadLengthDisplay.canvasToBlocks(
            canvasLength, network, road, lengthCoordinates);
        cachedWorldPerCanvas = (canvasLength > 1e-6f && worldLength > 1e-6f)
            ? (worldLength / canvasLength)
            : 1f;
        validationLength = canvasLength;
        syncDrafts(road);
        clampSelection();

        // 通长滑动条置顶；平面示意与设施列表同宽落在左列。
        renderOverviewScrub(road, canvasLength, chainageDisplay, onHistory);
        ImGui.spacing();

        float totalWidth = ImGui.getContentRegionAvailX();
        float bodyHeight = ImGui.getContentRegionAvailY();
        float spacing = ImGui.getStyle().getItemSpacingX();
        // 左栏至少容纳平面示意单行图例（起点/终点/标记/当前位置）。
        float legendRailMin = RoadStationPlanSchematicRenderer.singleRowLegendMinWidth()
            + ImGui.getStyle().getWindowPaddingX() * 2f;
        float railWidth = Math.max(legendRailMin, (totalWidth - spacing) * FACILITY_RAIL_WIDTH_FRACTION);
        railWidth = Math.min(railWidth, Math.max(legendRailMin, totalWidth - spacing - 160f));
        float detailWidth = Math.max(160f, totalWidth - spacing - railWidth);
        float startX = ImGui.getCursorPosX();
        float startY = ImGui.getCursorPosY();

        ImGui.setCursorPos(startX, startY);
        ImGui.beginChild("##facility_station_rail", railWidth, bodyHeight, true, ImGuiWindowFlags.None);
        try {
            renderPlanSchematic(network, road, canvasLength);
            ImGui.spacing();
            renderFacilityRail(road, canvasLength, chainageDisplay, onHistory);
        } finally {
            ImGui.endChild();
        }

        ImGui.setCursorPos(startX + railWidth + spacing, startY);
        ImGui.beginChild("##facility_detail", detailWidth, bodyHeight, true, ImGuiWindowFlags.None);
        try {
            renderDetailPane(ctx, canvasLength, chainageDisplay, onHistory);
        } finally {
            ImGui.endChild();
        }

        if (ImGui.isWindowFocused(ImGuiFocusedFlags.RootAndChildWindows)
                && !ImGui.getIO().getWantTextInput()
                && selectedIndex >= 0 && selectedIndex < drafts.size()
                && ImGui.isKeyPressed(ImGuiKey.Delete)) {
            deleteSelectedRun(road, onHistory);
        }

        if (draftsDirty) {
            applyDraftsIfChanged(road);
        }
    }

    private float fastCanvasToWorld(float canvasStation) {
        return canvasStation * cachedWorldPerCanvas;
    }

    private float fastWorldToCanvas(float worldStation) {
        return cachedWorldPerCanvas > 1e-6f ? (worldStation / cachedWorldPerCanvas) : worldStation;
    }

    private void renderPlanSchematic(RoadNetwork network, Road road, float roadLength) {
        float canvasMax = Math.max(0.001f, roadLength);
        playheadStation = Math.clamp(playheadStation, 0f, canvasMax);
        // 先画非选中区间，最后画选中区间避免被遮挡。
        List<RoadStationPlanSchematicRenderer.StationInterval> intervals = new ArrayList<>(drafts.size());
        for (int i = 0; i < drafts.size(); i++) {
            if (i == selectedIndex) {
                continue;
            }
            FacilityRunDraft draft = drafts.get(i);
            float end = draft.openEnded ? canvasMax : draft.endStation;
            intervals.add(new RoadStationPlanSchematicRenderer.StationInterval(
                draft.startStation, end, false));
        }
        if (selectedIndex >= 0 && selectedIndex < drafts.size()) {
            FacilityRunDraft draft = drafts.get(selectedIndex);
            float end = draft.openEnded ? canvasMax : draft.endStation;
            intervals.add(new RoadStationPlanSchematicRenderer.StationInterval(
                draft.startStation, end, true));
        }
        // 左列窄宽：示意高度随列宽收敛，给下方设施列表留空间。
        float planHeight = Math.clamp(ImGui.getContentRegionAvailX() * 0.9f, 96f, 132f);
        Float clicked = RoadStationPlanSchematicRenderer.render(
            network,
            road,
            playheadStation,
            canvasMax,
            List.of(),
            intervals,
            planHeight);
        if (clicked == null) {
            return;
        }
        playheadStation = Math.clamp(clicked, 0f, canvasMax);
        int owner = coveringDraftIndex(playheadStation, canvasMax);
        if (owner >= 0 && owner != selectedIndex) {
            selectIndex(owner, false);
        }
    }

    private void renderOverviewScrub(
            Road road,
            float roadLength,
            ChainageDisplayContext chainageDisplay,
            Runnable onHistory) {
        float canvasMax = Math.max(0.001f, roadLength);
        playheadStation = Math.clamp(playheadStation, 0f, canvasMax);
        float worldMax = Math.max(0.001f, worldLength > 0f ? worldLength : canvasMax);
        float worldPlayhead = Math.clamp(fastCanvasToWorld(playheadStation), 0f, worldMax);
        float avail = ImGui.getContentRegionAvailX();
        float spacing = ImGui.getStyle().getItemSpacingX();
        float templateW = Math.clamp(avail * 0.24f, 108f, 156f);
        float sliderW = Math.max(80f, avail - spacing - templateW);
        float[] station = {worldPlayhead};
        ImGui.setNextItemWidth(sliderW);
        boolean sliderChanged = ImGui.sliderFloat(
            "##facility_playhead", station, 0, worldMax, RoadUiFormat.SLIDER_METERS);
        boolean sliderActive = ImGui.isItemActive();
        boolean sliderHovered = ImGui.isItemHovered();
        if (sliderChanged) {
            playheadStation = Math.clamp(fastWorldToCanvas(station[0]), 0f, canvasMax);
        }

        boolean moveSelected = ImGui.getIO().getKeyShift();
        if (sliderActive && moveSelected && selectedIndex >= 0 && selectedIndex < drafts.size()) {
            if (!intervalDragCheckpointPushed) {
                if (onHistory != null) {
                    onHistory.run();
                }
                intervalDragCheckpointPushed = true;
            }
            if (translateSelectedInterval(playheadStation, canvasMax)) {
                markDraftsDirty();
            }
        } else if (sliderActive && !moveSelected) {
            int owner = coveringDraftIndex(playheadStation, canvasMax);
            if (owner >= 0 && owner != selectedIndex) {
                selectIndex(owner, false);
            }
        }
        if (!sliderActive) {
            intervalDragCheckpointPushed = false;
        }
        boolean markerHovered = drawIntervalMarkersOnSlider(roadLength, chainageDisplay, sliderActive);
        if (sliderHovered && !sliderActive && !markerHovered) {
            UIUtils.setTooltip(PlotI18n.tr("plugin.road.station_facility_playhead_hint"));
        }

        ImGui.sameLine(0f, spacing);
        ImGui.setNextItemWidth(templateW);
        if (ImGui.beginCombo("##facility_templates", PlotI18n.tr("plugin.road.station_facility_template"))) {
            if (ImGui.selectable(PlotI18n.tr("plugin.road.station_facility_template.full_guardrail"))) {
                applyQuickTemplate(road, onHistory, RoadFacilityKind.GUARDRAIL, RoadFacilitySide.BOTH, 2f);
            }
            if (ImGui.selectable(PlotI18n.tr("plugin.road.station_facility_template.left_wall"))) {
                applyQuickTemplate(road, onHistory, RoadFacilityKind.RETAINING_WALL, RoadFacilitySide.LEFT, 3f);
            }
            if (ImGui.selectable(PlotI18n.tr("plugin.road.station_facility_template.right_wall"))) {
                applyQuickTemplate(road, onHistory, RoadFacilityKind.RETAINING_WALL, RoadFacilitySide.RIGHT, 3f);
            }
            ImGui.separator();
            if (ImGui.selectable(PlotI18n.tr("plugin.road.station_facility_template.clear_all"))) {
                if (!drafts.isEmpty()) {
                    if (onHistory != null) {
                        onHistory.run();
                    }
                    drafts.clear();
                    selectedIndex = -1;
                    markDraftsDirty();
                    applyDraftsIfChanged(road);
                }
            }
            ImGui.endCombo();
        }
        // 为滑块下方选中三角预留空间。
        ImGui.dummy(0f, 6f);
    }

    private void applyQuickTemplate(
            Road road,
            Runnable onHistory,
            RoadFacilityKind kind,
            RoadFacilitySide side,
            float height) {
        if (onHistory != null) {
            onHistory.run();
        }
        FacilityRunDraft draft = new FacilityRunDraft();
        draft.startStation = 0f;
        draft.endStation = Math.max(1f, canvasLength);
        draft.openEnded = true;
        draft.kind = kind;
        draft.side = side;
        draft.height = height;
        drafts.add(draft);
        selectIndex(drafts.size() - 1, true);
        markDraftsDirty();
        applyDraftsIfChanged(road);
    }

    /** Shift+拖：闭区间保持长度平移；open-end 只移 start（禁止移到终点形成零长区间）。 */
    private boolean translateSelectedInterval(float newPlayhead, float canvasMax) {
        FacilityRunDraft draft = drafts.get(selectedIndex);
        float oldStart = draft.startStation;
        float delta = newPlayhead - oldStart;
        if (Math.abs(delta) < 1e-6f) {
            return false;
        }
        float minStep = Math.min(fastWorldToCanvas(0.1f), canvasMax * 0.5f);
        if (draft.openEnded) {
            draft.startStation = Math.clamp(newPlayhead, 0f, Math.max(0f, canvasMax - minStep));
            return Math.abs(draft.startStation - oldStart) > 1e-6f;
        }
        float span = Math.max(minStep, draft.endStation - draft.startStation);
        float newStart = Math.clamp(oldStart + delta, 0f, Math.max(0f, canvasMax - span));
        draft.startStation = newStart;
        draft.endStation = Math.min(canvasMax, newStart + span);
        return true;
    }

    private boolean drawIntervalMarkersOnSlider(
            float roadLength, ChainageDisplayContext chainageDisplay, boolean sliderActive) {
        if (drafts.isEmpty() || roadLength <= 1e-6f) {
            return false;
        }
        float x0 = ImGui.getItemRectMinX();
        float y0 = ImGui.getItemRectMinY();
        float x1 = ImGui.getItemRectMaxX();
        float y1 = ImGui.getItemRectMaxY();
        float trackW = x1 - x0;
        float trackH = y1 - y0;
        if (trackW < 8f || trackH < 4f) {
            return false;
        }
        float pad = Math.min(6f, trackW * 0.02f);
        float usable0 = x0 + pad;
        float usable1 = x1 - pad;
        float usableW = Math.max(1f, usable1 - usable0);

        ImDrawList drawList = ImGui.getWindowDrawList();
        float mouseX = ImGui.getMousePosX();
        float mouseY = ImGui.getMousePosY();
        boolean click = ImGui.isMouseClicked(ImGuiMouseButton.Left);
        int hoveredIndex = -1;

        float worldMax = Math.max(0.001f, worldLength > 0f ? worldLength : roadLength);
        float markTop = y0 + 2f;
        float markBot = y1 - 2f;
        float midY = (markTop + markBot) * 0.5f;

        // 先画非选中区间，最后画选中区间置顶。
        for (int pass = 0; pass < 2; pass++) {
            boolean drawSelectedPass = pass == 1;
            for (int i = 0; i < drafts.size(); i++) {
                boolean selected = i == selectedIndex;
                if (selected != drawSelectedPass) {
                    continue;
                }
                FacilityRunDraft draft = drafts.get(i);
                float worldStart = fastCanvasToWorld(draft.startStation);
                float endCanvas = draft.openEnded ? roadLength : draft.endStation;
                float worldEnd = fastCanvasToWorld(endCanvas);
                float t0 = Math.clamp(worldStart / worldMax, 0f, 1f);
                float t1 = Math.clamp(worldEnd / worldMax, 0f, 1f);
                float mx0 = usable0 + usableW * t0;
                float mx1 = usable0 + usableW * Math.max(t0, t1);

                String validation = validateDraft(draft, roadLength);
                int color = validation != null
                    ? PluginUiColors.WARNING
                    : (selected ? PluginUiColors.ACCENT_BLUE : PluginUiColors.HINT_GRAY);

                drawList.addLine(mx0, midY, mx1, midY, color, selected ? 3f : 2f);
                drawList.addLine(mx0, markTop, mx0, markBot, color, selected ? 2.5f : 1.5f);
                drawList.addLine(mx1, markTop, mx1, markBot, color, selected ? 2.5f : 1.5f);
                if (selected) {
                    float tipY = y1 + 1f;
                    float baseY = tipY + 6f;
                    float midX = (mx0 + mx1) * 0.5f;
                    drawList.addTriangleFilled(midX, tipY, midX - 4.5f, baseY, midX + 4.5f, baseY, color);
                }

                float hitPad = 6f;
                if (!sliderActive && mouseX >= mx0 - hitPad && mouseX <= mx1 + hitPad
                        && mouseY >= y0 - 2f && mouseY <= y1 + 8f) {
                    hoveredIndex = i;
                }
            }
        }

        if (hoveredIndex >= 0) {
            FacilityRunDraft hovered = drafts.get(hoveredIndex);
            String tip = formatRailLabel(
                hovered, chainageDisplay, lengthNetwork, lengthRoad, lengthCoordinates);
            String validation = validateDraft(hovered, roadLength);
            if (validation != null) {
                tip = tip + "\n" + validation;
            }
            UIUtils.setTooltip(tip);
            if (click && hoveredIndex != selectedIndex && !ImGui.isMouseDragging(ImGuiMouseButton.Left)) {
                selectIndex(hoveredIndex, true);
            }
            return true;
        }
        return false;
    }

    private void renderFacilityRail(
            Road road,
            float roadLength,
            ChainageDisplayContext chainageDisplay,
            Runnable onHistory) {
        if (drafts.isEmpty()) {
            RoadUiWidgets.textWrappedColored(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.road.station_facility_none"));
        }

        float footerH = ImGui.getFrameHeightWithSpacing() + 4f;
        float listHeight = Math.max(40f, ImGui.getContentRegionAvailY() - footerH);
        ImGui.beginChild("##facility_station_list", 0f, listHeight, false);
        try {
            for (int i = 0; i < drafts.size(); i++) {
                FacilityRunDraft draft = drafts.get(i);
                ImGui.pushID(i);
                String validation = validateDraft(draft, roadLength);
                String label = formatRailLabel(
                    draft, chainageDisplay, lengthNetwork, lengthRoad, lengthCoordinates);
                boolean selected = i == selectedIndex;
                int stylePushes = 0;
                if (selected) {
                    ImGui.pushStyleColor(ImGuiCol.Header, PluginUiColors.ACCENT_BLUE);
                    ImGui.pushStyleColor(ImGuiCol.HeaderHovered, PluginUiColors.ACCENT_BLUE);
                    ImGui.pushStyleColor(ImGuiCol.HeaderActive, PluginUiColors.ACCENT_BLUE);
                    stylePushes += 3;
                }
                if (validation != null) {
                    ImGui.pushStyleColor(ImGuiCol.Text, PluginUiColors.INVALID);
                    stylePushes++;
                }
                if (ImGui.selectable(label + "##rail", selected, ImGuiSelectableFlags.AllowDoubleClick)) {
                    selectIndex(i, true);
                }
                if (stylePushes > 0) {
                    ImGui.popStyleColor(stylePushes);
                }
                if (validation != null && ImGui.isItemHovered()) {
                    UIUtils.setTooltip(validation);
                }
                ImGui.popID();
            }
        } finally {
            ImGui.endChild();
        }

        renderFacilityRailFooter(road, roadLength, onHistory);
    }

    private void renderFacilityRailFooter(Road road, float roadLength, Runnable onHistory) {
        float avail = ImGui.getContentRegionAvailX();
        float spacing = ImGui.getStyle().getItemSpacingX();
        boolean canCopyOrDelete = selectedIndex >= 0 && selectedIndex < drafts.size();
        float deleteW = Math.clamp(avail * 0.26f, 44f, 64f);
        float copyW = Math.clamp(avail * 0.26f, 44f, 64f);
        float addW = Math.max(60f, avail - spacing * 2f - deleteW - copyW);

        if (ImGui.button(PlotI18n.tr("plugin.road.station_facility_add") + "##facility_add", addW, 0)) {
            if (onHistory != null) {
                onHistory.run();
            }
            drafts.add(FacilityRunDraft.defaultRun(roadLength, playheadStation));
            selectIndex(drafts.size() - 1, true);
            markDraftsDirty();
            applyDraftsIfChanged(road);
        }
        ImGui.sameLine(0f, spacing);

        if (!canCopyOrDelete) {
            ImGui.beginDisabled();
        }
        if (ImGui.button(PlotI18n.tr("plugin.road.station_facility_duplicate") + "##facility_dup", copyW, 0)
                && canCopyOrDelete) {
            if (onHistory != null) {
                onHistory.run();
            }
            FacilityRunDraft src = drafts.get(selectedIndex);
            FacilityRunDraft copy = duplicateRun(src, roadLength);
            drafts.add(copy);
            selectIndex(drafts.size() - 1, true);
            markDraftsDirty();
            applyDraftsIfChanged(road);
        }
        if (ImGui.isItemHovered()) {
            UIUtils.setTooltip(PlotI18n.tr("plugin.road.station_facility_duplicate_hint"));
        }
        ImGui.sameLine(0f, spacing);

        ImGui.pushStyleColor(ImGuiCol.Button, PluginUiColors.DELETE);
        ImGui.pushStyleColor(ImGuiCol.ButtonHovered, PluginUiColors.DELETE_HOVER);
        ImGui.pushStyleColor(ImGuiCol.ButtonActive, PluginUiColors.DELETE_ACTIVE);
        boolean deleted = ImGui.button(PlotI18n.tr("plugin.road.delete") + "##facility_delete", deleteW, 0);
        ImGui.popStyleColor(3);
        if (!canCopyOrDelete) {
            ImGui.endDisabled();
        }
        if (deleted && canCopyOrDelete) {
            deleteSelectedRun(road, onHistory);
        }
    }

    private FacilityRunDraft duplicateRun(FacilityRunDraft src, float roadLength) {
        FacilityRunDraft copy = new FacilityRunDraft();
        float span = src.openEnded
            ? Math.max(fastWorldToCanvas(10f), roadLength * 0.1f)
            : Math.max(fastWorldToCanvas(1f), src.endStation - src.startStation);
        float start = src.openEnded ? src.startStation : Math.min(roadLength - Math.min(span, roadLength), src.endStation);
        copy.startStation = Math.max(0f, start);
        copy.endStation = Math.min(roadLength, copy.startStation + span);
        if (copy.endStation <= copy.startStation + 1e-4f) {
            copy.startStation = Math.max(0f, roadLength - Math.min(span, roadLength));
            copy.endStation = roadLength;
        }
        copy.openEnded = false;
        copy.kind = src.kind;
        copy.side = src.side;
        copy.height = src.height;
        copy.materialBuffer.set(src.materialBuffer.get());
        return copy;
    }

    private void renderDetailPane(
            RoadUiContext ctx,
            float roadLength,
            ChainageDisplayContext chainageDisplay,
            Runnable onHistory) {
        // 固定 ID：scrub 时不因选中项变化打断详情交互。
        ImGui.pushID("facility_detail");
        try {
            if (selectedIndex < 0 || selectedIndex >= drafts.size()) {
                RoadUiWidgets.textWrappedColored(
                    PluginUiColors.HINT_GRAY,
                    PlotI18n.tr("plugin.road.station_facility_none"));
            } else {
                FacilityRunDraft draft = drafts.get(selectedIndex);
                renderDetailFields(ctx, draft, roadLength, chainageDisplay, onHistory);
            }
            renderDetailFooterHint();
        } finally {
            ImGui.popID();
        }
    }

    /** 参数面板底部说明，贴底显示。 */
    private void renderDetailFooterHint() {
        String hint = PlotI18n.tr("plugin.road.station_facility_hint");
        float textW = Math.max(40f, ImGui.getContentRegionAvailX());
        float textH = ImGui.calcTextSize(hint, false, textW).y;
        float pad = ImGui.getStyle().getItemSpacingY();
        float avail = ImGui.getContentRegionAvailY();
        if (avail > textH + pad) {
            ImGui.setCursorPosY(ImGui.getCursorPosY() + avail - textH - pad);
        } else {
            ImGui.spacing();
        }
        RoadUiWidgets.textWrappedColored(PluginUiColors.HINT_GRAY, hint);
    }

    private void renderDetailFields(
            RoadUiContext ctx,
            FacilityRunDraft draft,
            float roadLength,
            ChainageDisplayContext chainageDisplay,
            Runnable onHistory) {
        // 每条草稿独立 ImGui ID：避免 Ctrl+Click 文本编辑滑块时点选另一条区间发生串写。
        ImGui.pushID(System.identityHashCode(draft));
        try {
            float canvasMax = Math.max(0.001f, roadLength);
            float worldMax = Math.max(0.001f, worldLength > 0f ? worldLength : canvasMax);
            float minWorldStep = Math.min(0.1f, worldMax * 0.5f);
            float minCanvasStep = fastWorldToCanvas(minWorldStep);

            float worldStart = Math.clamp(fastCanvasToWorld(draft.startStation), 0f, Math.max(0f, worldMax - minWorldStep));
            float[] start = {worldStart};
            ImGui.setNextItemWidth(ImGui.getContentRegionAvailX());
            boolean startEdited = ImGui.sliderFloat(
                PlotI18n.tr("plugin.road.station_facility_start") + "##start", start,
                0, Math.max(0f, worldMax - minWorldStep), RoadUiFormat.SLIDER_METERS);
            if (startEdited) {
                if (!startSliderCheckpointPushed && onHistory != null) {
                    onHistory.run();
                    startSliderCheckpointPushed = true;
                }
                draft.startStation = Math.clamp(fastWorldToCanvas(start[0]), 0f, canvasMax);
                if (!draft.openEnded && draft.endStation <= draft.startStation + 1e-6f) {
                    draft.endStation = Math.min(canvasMax, draft.startStation + Math.max(minCanvasStep, fastWorldToCanvas(1f)));
                }
                markDraftsDirty();
            }
            if (!ImGui.isItemActive()) {
                startSliderCheckpointPushed = false;
            }

            ImBoolean openEnded = new ImBoolean(draft.openEnded);
            if (ImGui.checkbox(PlotI18n.tr("plugin.road.station_facility_open_end") + "##open", openEnded)) {
                if (onHistory != null) {
                    onHistory.run();
                }
                draft.openEnded = openEnded.get();
                if (!draft.openEnded) {
                    // 取消勾选「至道路终点」时确保 endStation 合法落在 (startStation, canvasMax]。
                    float defaultSpan = Math.max(minCanvasStep, fastWorldToCanvas(10f));
                    if (draft.startStation >= canvasMax - minCanvasStep) {
                        draft.startStation = Math.max(0f, canvasMax - minCanvasStep);
                    }
                    if (!Float.isFinite(draft.endStation)
                            || draft.endStation <= draft.startStation + 1e-4f
                            || draft.endStation > canvasMax + 1e-4f) {
                        draft.endStation = Math.min(canvasMax, draft.startStation + defaultSpan);
                    }
                }
                markDraftsDirty();
            }

            if (!draft.openEnded) {
                float worldEnd = fastCanvasToWorld(draft.endStation);
                float worldStartMin = fastCanvasToWorld(draft.startStation);
                float endMin = Math.min(worldMax, worldStartMin + minWorldStep);
                worldEnd = Math.clamp(worldEnd, endMin, worldMax);
                float[] end = {worldEnd};
                ImGui.setNextItemWidth(ImGui.getContentRegionAvailX());
                boolean endEdited = ImGui.sliderFloat(
                    PlotI18n.tr("plugin.road.station_facility_end") + "##end",
                    end,
                    endMin,
                    worldMax,
                    RoadUiFormat.SLIDER_METERS);
                if (endEdited) {
                    if (!endSliderCheckpointPushed && onHistory != null) {
                        onHistory.run();
                        endSliderCheckpointPushed = true;
                    }
                    draft.endStation = Math.clamp(fastWorldToCanvas(end[0]), 0f, canvasMax);
                    markDraftsDirty();
                }
                if (!ImGui.isItemActive()) {
                    endSliderCheckpointPushed = false;
                }
            }

            ImInt kindIndex = new ImInt(draft.kind.ordinal());
            ImGui.setNextItemWidth(ImGui.getContentRegionAvailX());
            if (ImGui.combo(
                PlotI18n.tr("plugin.road.station_facility_kind") + "##kind",
                kindIndex,
                kindLabels())) {
                if (onHistory != null) {
                    onHistory.run();
                }
                draft.kind = KINDS[kindIndex.get()];
                markDraftsDirty();
            }

            ImInt sideIndex = new ImInt(draft.side.ordinal());
            ImGui.setNextItemWidth(ImGui.getContentRegionAvailX());
            if (ImGui.combo(
                PlotI18n.tr("plugin.road.station_facility_side") + "##side",
                sideIndex,
                sideLabels())) {
                if (onHistory != null) {
                    onHistory.run();
                }
                draft.side = SIDES[sideIndex.get()];
                markDraftsDirty();
            }

            renderMaterialPicker(ctx, draft, onHistory);

            if (draft.kind == RoadFacilityKind.RETAINING_WALL) {
                float[] height = {draft.height};
                ImGui.setNextItemWidth(ImGui.getContentRegionAvailX());
                boolean heightEdited = ImGui.sliderFloat(
                    PlotI18n.tr("plugin.road.station_facility_height") + "##height",
                    height,
                    1f,
                    8f,
                    RoadUiFormat.SLIDER);
                if (heightEdited) {
                    if (!heightSliderCheckpointPushed && onHistory != null) {
                        onHistory.run();
                        heightSliderCheckpointPushed = true;
                    }
                    draft.height = height[0];
                    markDraftsDirty();
                }
                if (!ImGui.isItemActive()) {
                    heightSliderCheckpointPushed = false;
                }
            }

            String validation = validateDraft(draft, roadLength);
            if (validation != null) {
                RoadUiWidgets.textWrappedColored(PluginUiColors.INVALID, validation);
            } else {
                RoadUiWidgets.textWrappedColored(
                    PluginUiColors.HINT_GRAY,
                    describeDraft(draft, chainageDisplay, roadLength));
                int overlapIdx = findOverlappingConflictIndex(selectedIndex, roadLength);
                if (overlapIdx >= 0) {
                    RoadUiWidgets.textWrappedColored(
                        PluginUiColors.WARNING,
                        PlotI18n.tr("plugin.road.station_facility_overlap_warning", overlapIdx + 1));
                }
            }
        } finally {
            ImGui.popID();
        }
    }

    private int findOverlappingConflictIndex(int index, float roadLength) {
        if (index < 0 || index >= drafts.size()) {
            return -1;
        }
        FacilityRunDraft a = drafts.get(index);
        float aEnd = a.openEnded ? roadLength : a.endStation;
        for (int i = 0; i < drafts.size(); i++) {
            if (i == index) {
                continue;
            }
            FacilityRunDraft b = drafts.get(i);
            if (b.kind != a.kind || !sidesConflict(a.side, b.side)) {
                continue;
            }
            float bEnd = b.openEnded ? roadLength : b.endStation;
            if (aEnd > b.startStation + 1e-4f && bEnd > a.startStation + 1e-4f) {
                return i;
            }
        }
        return -1;
    }

    private static boolean sidesConflict(RoadFacilitySide a, RoadFacilitySide b) {
        return a == b || a == RoadFacilitySide.BOTH || b == RoadFacilitySide.BOTH;
    }

    /** 材质覆盖：按钮打开方块选择器；空值表示沿用默认。 */
    private void renderMaterialPicker(RoadUiContext ctx, FacilityRunDraft draft, Runnable onHistory) {
        String raw = draft.materialBuffer.get();
        boolean hasOverride = raw != null && !raw.isBlank();
        String defaultBlockId = draft.kind == RoadFacilityKind.RETAINING_WALL
            ? "minecraft:cobblestone"
            : "minecraft:oak_fence";
        String effectiveBlockId = hasOverride ? raw.trim() : defaultBlockId;
        RoadUiWidgets.textWrappedColored(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr("plugin.road.station_facility_material"));
        String display = hasOverride
            ? RoadMaterialUtils.getDisplayName(raw.trim())
            : PlotI18n.tr("plugin.road.station_facility_material_default",
                RoadMaterialUtils.getDisplayName(defaultBlockId));
        String resetLabel = PlotI18n.tr("plugin.road.station_facility_material_reset");
        float avail = ImGui.getContentRegionAvailX();
        float swatchSize = ImGui.getFrameHeight();
        float gap = ImGui.getStyle().getItemSpacingX();
        float clearW = hasOverride ? ImGui.calcTextSize(resetLabel).x + 16f : 0f;
        float pickW = Math.max(48f, avail - swatchSize - gap - (hasOverride ? clearW + gap : 0f));

        RoadUiWidgets.renderMaterialSwatch(effectiveBlockId, swatchSize);
        ImGui.sameLine(0f, gap);
        if (ImGui.button(display + "##facility_material_pick", pickW, 0)) {
            String current = hasOverride ? raw.trim() : "";
            RoadUiWidgets.openBlockPicker(current, blockId -> {
                if (!drafts.contains(draft)) {
                    return;
                }
                String next = blockId != null ? blockId.trim() : "";
                if (Objects.equals(next, draft.materialBuffer.get().trim())) {
                    return;
                }
                if (onHistory != null) {
                    onHistory.run();
                }
                draft.materialBuffer.set(next);
                markDraftsDirty();
            });
        }
        if (ImGui.isItemHovered()) {
            UIUtils.setTooltip(PlotI18n.tr("plugin.road.select_block_hint"));
        }
        if (hasOverride) {
            ImGui.sameLine(0f, gap);
            if (ImGui.button(resetLabel + "##facility_material_clear", clearW, 0)) {
                if (onHistory != null) {
                    onHistory.run();
                }
                draft.materialBuffer.set("");
                markDraftsDirty();
            }
        }
    }

    private String describeDraft(
            FacilityRunDraft draft,
            ChainageDisplayContext chainageDisplay,
            float roadLength) {
        String start = com.plot.plugin.road.station.RoadStationing.format(
            fastCanvasToWorld(draft.startStation),
            com.plot.plugin.road.station.RoadStationFormat.DISTANCE_METERS);
        String end = draft.openEnded
            ? com.plot.plugin.road.station.RoadStationing.format(
                fastCanvasToWorld(roadLength),
                com.plot.plugin.road.station.RoadStationFormat.DISTANCE_METERS)
            : com.plot.plugin.road.station.RoadStationing.format(
                fastCanvasToWorld(draft.endStation),
                com.plot.plugin.road.station.RoadStationFormat.DISTANCE_METERS);
        return StationFacilityResolver.describeLabels(
            start,
            end,
            draft.kind,
            draft.side,
            draft.kind == RoadFacilityKind.RETAINING_WALL ? (Double) (double) draft.height : null,
            normalizeMaterial(draft.materialBuffer.get()));
    }

    private void deleteSelectedRun(Road road, Runnable onHistory) {
        int index = selectedIndex;
        if (index < 0 || index >= drafts.size()) {
            return;
        }
        if (onHistory != null) {
            onHistory.run();
        }
        drafts.remove(index);
        if (drafts.isEmpty()) {
            selectedIndex = -1;
        } else {
            selectIndex(Math.min(index, drafts.size() - 1), true);
        }
        markDraftsDirty();
        applyDraftsIfChanged(road);
    }

    private void selectIndex(int index, boolean syncPlayhead) {
        selectedIndex = index;
        if (syncPlayhead && index >= 0 && index < drafts.size()) {
            playheadStation = drafts.get(index).startStation;
        }
    }

    private void clampSelection() {
        if (drafts.isEmpty()) {
            selectedIndex = -1;
            return;
        }
        if (selectedIndex < 0 || selectedIndex >= drafts.size()) {
            selectedIndex = 0;
            playheadStation = drafts.getFirst().startStation;
        }
    }

    /** 覆盖 playhead 的第一条草稿；无覆盖则 -1。 */
    private int coveringDraftIndex(float chainage, float roadEnd) {
        for (int i = 0; i < drafts.size(); i++) {
            FacilityRunDraft draft = drafts.get(i);
            if (chainage + 1e-4f < draft.startStation) {
                continue;
            }
            float end = draft.openEnded ? roadEnd : draft.endStation;
            if (chainage <= end + 1e-4f) {
                return i;
            }
        }
        return -1;
    }

    private String formatRailLabel(
            FacilityRunDraft draft,
            ChainageDisplayContext chainageDisplay,
            RoadNetwork network,
            Road road,
            ICoordinateService coordinates) {
        String start = com.plot.plugin.road.station.RoadStationing.format(
            fastCanvasToWorld(draft.startStation),
            com.plot.plugin.road.station.RoadStationFormat.DISTANCE_METERS);
        String end = draft.openEnded
            ? "…"
            : com.plot.plugin.road.station.RoadStationing.format(
                fastCanvasToWorld(draft.endStation),
                com.plot.plugin.road.station.RoadStationFormat.DISTANCE_METERS);
        return start + "-" + end + " "
            + kindLabel(draft.kind) + " · " + sideLabel(draft.side);
    }

    private static String kindLabel(RoadFacilityKind kind) {
        if (kind == RoadFacilityKind.RETAINING_WALL) {
            return PlotI18n.tr("plugin.road.station_facility_kind.retaining_wall");
        }
        return PlotI18n.tr("plugin.road.station_facility_kind.guardrail");
    }

    private static String sideLabel(RoadFacilitySide side) {
        return switch (side) {
            case LEFT -> PlotI18n.tr("plugin.road.station_facility_side.left");
            case RIGHT -> PlotI18n.tr("plugin.road.station_facility_side.right");
            case BOTH -> PlotI18n.tr("plugin.road.station_facility_side.both");
        };
    }

    private void syncDrafts(Road road) {
        if (syncedRoad == road && syncedFacilities == road.getStationFacilities()) {
            return;
        }
        syncedRoad = road;
        syncedFacilities = road.getStationFacilities();
        drafts.clear();
        draftsDirty = false;
        if (road.getStationFacilities() == null) {
            selectedIndex = -1;
            return;
        }
        for (StationFacilityRun run : road.getStationFacilities().sortedRuns()) {
            drafts.add(FacilityRunDraft.fromRun(run));
        }
        if (!drafts.isEmpty()) {
            if (selectedIndex < 0 || selectedIndex >= drafts.size()) {
                selectedIndex = 0;
                playheadStation = drafts.getFirst().startStation;
            }
        } else {
            selectedIndex = -1;
        }
    }

    private void applyDraftsIfChanged(Road road) {
        if (!draftsDirty) {
            return;
        }
        if (hasInvalidDrafts()) {
            return;
        }
        List<StationFacilityRun> built = buildRuns(drafts);
        built.sort(java.util.Comparator
            .comparingDouble(StationFacilityRun::getStartStation)
            .thenComparing(run -> run.getEndStation() == null ? Double.MAX_VALUE : run.getEndStation()));
        List<StationFacilityRun> current = road.getStationFacilities() != null
            ? road.getStationFacilities().sortedRuns()
            : List.of();
        if (runsEqual(current, built)) {
            draftsDirty = false;
            return;
        }
        road.setStationFacilities(built.isEmpty() ? null : new RoadStationFacilities(built));
        syncedFacilities = road.getStationFacilities();
        draftsDirty = false;
    }

    public boolean hasInvalidDrafts() {
        for (var draft : drafts) {
            if (validateDraft(draft, (float) validationLength) != null) return true;
        }
        return false;
    }

    private static String[] kindLabels() {
        return new String[] {
            PlotI18n.tr("plugin.road.station_facility_kind.retaining_wall"),
            PlotI18n.tr("plugin.road.station_facility_kind.guardrail")
        };
    }

    private static String[] sideLabels() {
        return new String[] {
            PlotI18n.tr("plugin.road.station_facility_side.left"),
            PlotI18n.tr("plugin.road.station_facility_side.right"),
            PlotI18n.tr("plugin.road.station_facility_side.both")
        };
    }

    private static String validateDraft(FacilityRunDraft draft, float roadLength) {
        if (!Float.isFinite(draft.startStation) || (!draft.openEnded && !Float.isFinite(draft.endStation))
                || draft.startStation < 0.0f
                || draft.startStation > roadLength + 1e-6f) {
            return PlotI18n.tr("plugin.road.station_facility_out_of_range");
        }
        if (!draft.openEnded && draft.endStation <= draft.startStation + 1e-6f) {
            return PlotI18n.tr("plugin.road.station_facility_end_before_start");
        }
        if (!draft.openEnded && draft.endStation > roadLength + 1e-6f) {
            return PlotI18n.tr("plugin.road.station_facility_out_of_range");
        }
        if (draft.kind == RoadFacilityKind.RETAINING_WALL
                && (!Float.isFinite(draft.height) || draft.height < 1f || draft.height > 8f)) {
            return PlotI18n.tr("plugin.road.station_facility_height_invalid");
        }
        return null;
    }

    static List<StationFacilityRun> buildRuns(List<FacilityRunDraft> drafts) {
        List<StationFacilityRun> runs = new ArrayList<>();
        for (FacilityRunDraft draft : drafts) {
            if (draft.startStation < 0.0f) {
                continue;
            }
            if (!draft.openEnded && draft.endStation <= draft.startStation) {
                continue;
            }
            try {
                runs.add(toRun(draft));
            } catch (IllegalArgumentException e) {
                LOGGER.debug("跳过非法设施草稿行: start={} kind={} ({})",
                    draft.startStation, draft.kind, e.toString());
            }
        }
        return runs;
    }

    static StationFacilityRun toRun(FacilityRunDraft draft) {
        Double endStation = draft.openEnded ? null : originalOrEdited(draft.endStation, draft.originalEndStation);
        Double height = draft.kind == RoadFacilityKind.RETAINING_WALL
            ? originalOrEdited(draft.height, draft.originalHeight) : null;
        String material = normalizeMaterial(draft.materialBuffer.get());
        return new StationFacilityRun(
            originalOrEdited(draft.startStation, draft.originalStartStation),
            endStation,
            draft.kind,
            draft.side,
            material,
            height);
    }

    private static double originalOrEdited(float value, Double original) {
        return original != null && Float.compare(value, original.floatValue()) == 0 ? original : value;
    }

    static boolean runsEqual(List<StationFacilityRun> left, List<StationFacilityRun> right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (int i = 0; i < left.size(); i++) {
            StationFacilityRun a = left.get(i);
            StationFacilityRun b = right.get(i);
            if (Double.compare(a.getStartStation(), b.getStartStation()) != 0) {
                return false;
            }
            if (!Objects.equals(a.getEndStation(), b.getEndStation())) {
                return false;
            }
            if (a.getKind() != b.getKind() || a.getSide() != b.getSide()) {
                return false;
            }
            if (!Objects.equals(a.getMaterial(), b.getMaterial())) {
                return false;
            }
            if (!Objects.equals(a.getHeight(), b.getHeight())) {
                return false;
            }
        }
        return true;
    }

    private static String normalizeMaterial(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static final class FacilityRunDraft {
        float startStation;
        float endStation;
        boolean openEnded;
        RoadFacilityKind kind = RoadFacilityKind.GUARDRAIL;
        RoadFacilitySide side = RoadFacilitySide.BOTH;
        float height = 2f;
        Double originalStartStation;
        Double originalEndStation;
        Double originalHeight;
        final ImString materialBuffer = new ImString(MAX_MATERIAL_LENGTH);

        static FacilityRunDraft fromRun(StationFacilityRun run) {
            FacilityRunDraft draft = new FacilityRunDraft();
            draft.startStation = (float) run.getStartStation();
            draft.originalStartStation = run.getStartStation();
            draft.originalEndStation = run.getEndStation();
            draft.originalHeight = run.getHeight();
            draft.openEnded = run.getEndStation() == null;
            draft.endStation = draft.openEnded ? draft.startStation + 10f : run.getEndStation().floatValue();
            draft.kind = run.getKind();
            draft.side = run.getSide();
            if (run.getHeight() != null) {
                draft.height = run.getHeight().floatValue();
            }
            if (run.getMaterial() != null) {
                draft.materialBuffer.set(run.getMaterial());
            }
            return draft;
        }

        static FacilityRunDraft defaultRun(double roadLength) {
            return defaultRun(roadLength, 0f);
        }

        static FacilityRunDraft defaultRun(double roadLength, float playheadStation) {
            FacilityRunDraft draft = new FacilityRunDraft();
            float length = (float) Math.max(0.0, roadLength);
            float span = (float) Math.max(10.0, roadLength * 0.1);
            float start = Math.clamp(playheadStation, 0f, length);
            if (start + Math.min(span, Math.max(0.1f, length)) > length + 1e-6f && length > 1e-6f) {
                start = Math.max(0f, length - Math.min(span, length));
            }
            draft.startStation = start;
            draft.endStation = Math.min(length, start + span);
            if (draft.endStation <= draft.startStation + 1e-6f && length > 1e-6f) {
                draft.endStation = length;
            }
            draft.openEnded = false;
            draft.kind = RoadFacilityKind.GUARDRAIL;
            draft.side = RoadFacilitySide.BOTH;
            return draft;
        }
    }
}
