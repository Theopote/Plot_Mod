package com.plot.plugin.road.profile;

import com.plot.plugin.road.pipeline.profile.BuildHeightSample;
import com.plot.plugin.road.station.RoadStationFormat;
import com.plot.plugin.road.station.RoadStationing;
import com.plot.plugin.road.vertical.FlatElevationProfileOverlay;
import com.plot.plugin.road.vertical.RoadElevationBounds;
import com.plot.plugin.road.vertical.RoadVerticalAlignment;
import com.plot.plugin.road.vertical.RoadVerticalMode;
import com.plot.plugin.road.vertical.VerticalProfileControlPoints;
import com.plot.plugin.road.vertical.VerticalAlignmentProfileOverlay;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.utils.PlotI18n;
import imgui.ImColor;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.ImVec2;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiMouseCursor;

import java.util.List;

/**
 * Road-level profile chart rendering and interaction (canonical road station 0...L).
 */
public final class RoadProfileChartRenderer {

    /** 与平面示意预览一致的深色底，突出地形/设计线对比。 */
    private static final int COLOR_BG = PluginUiColors.MAP_BG;
    private static final int COLOR_GROUND = ProfileChartSeriesStyle.RAW_TERRAIN;
    private static final int COLOR_DESIGN = ProfileChartSeriesStyle.DESIGN_PROFILE;
    private static final int COLOR_BUILD = ProfileChartSeriesStyle.BUILD_PROFILE;
    private static final int COLOR_BUILD_STALE = ProfileChartSeriesStyle.BUILD_PROFILE_STALE;
    private static final int COLOR_LABEL = 0x88AAAAAA;
    private static final int COLOR_WORLD_BOUND = 0x66FFB84D;
    private static final int COLOR_GRID = 0x18FFFFFF;
    private static final int COLOR_CONTROL = 0xFFFFC04D;
    private static final int COLOR_CONTROL_SELECTED = 0xFFFFFFFF;
    private static final int COLOR_CONTROL_INVALID = PluginUiColors.ERROR;
    private static final int COLOR_ENDPOINT = 0xFFFFE066;
    private static final int COLOR_JUNCTION_FIXED = 0xFF9AA0A6;
    private static final int COLOR_USER_LOCKED = 0xFF7EB6FF;
    private static final int COLOR_CURVE_HANDLE = 0xFF88DDFF;
    private static final int COLOR_CURVE_HANDLE_SELECTED = 0xFFFFFFFF;
    /** 琥珀黄：与现状地形亮蓝、设计线绿色区分。 */
    private static final int COLOR_PLAYHEAD = ImColor.rgba(255, 200, 64, 255);
    private static final int COLOR_FILL_SHADE = ImColor.rgba(255, 165, 70, 34);
    private static final int COLOR_CUT_SHADE = ImColor.rgba(80, 195, 255, 34);
    private static final int COLOR_CROSSHAIR = 0x55FFFFFF;
    private static final int COLOR_READOUT_BG = 0xCC181B22;
    private static final int COLOR_GRADE_LABEL = 0xCCDFE6EE;
    private static final int COLOR_GRADE_PILL_BG = 0xAA14171D;
    private static final float DRAG_THRESHOLD_PX = 5f;
    private static final float DASH_LENGTH = 6f;
    private static final float DASH_GAP = 4f;
    private static RoadProfilePlotRange frozenDragPlotRange;

    private RoadProfileChartRenderer() {
    }

    public static void renderOverview(
            RoadProfileChartData chart,
            VerticalAlignmentProfileOverlay design,
            List<RoadProfileIntersection> intersections,
            float chartHeight,
            FlatElevationProfileOverlay flatOverlay,
            ProfileChartRenderMode mode,
            RoadVerticalMode verticalMode) {
        if (chart == null || !chart.canRenderChart()) {
            return;
        }
        float width = ImGui.getContentRegionAvail().x;
        if (width < 40f) {
            return;
        }
        ImVec2 origin = ImGui.getCursorScreenPos();
        ImDrawList drawList = ImGui.getWindowDrawList();
        ProfileChartLayout layout = ProfileChartLayout.fromOuterRect(
            origin.x, origin.y, width, chartHeight, mode);
        RoadProfilePlotRange range = plotRange(chart, design, List.of(), intersections, flatOverlay);
        drawBackground(drawList, layout);
        drawAxesAndGrid(drawList, layout, range, mode, 1.0);
        drawList.pushClipRect(
            layout.plotLeft() - 2f, layout.plotTop() - 2f,
            layout.plotRight() + 2f, layout.plotBottom() + 2f, true);
        try {
            drawSeries(
                drawList, layout, range, chart, design, flatOverlay, mode,
                ProfileChartGuideSemantics.fromVerticalMode(verticalMode),
                false,
                mode.showBuildProfileLine());
            ProfileChartIntersectionSupport.drawIntersectionMarkers(
                drawList, intersections, -1, layout,
                range.totalStation(), range.minElevation(), range.maxElevation(), mode);
        } finally {
            drawList.popClipRect();
        }
        ImGui.invisibleButton("##road_profile_overview_surface", width, chartHeight);
    }

    /**
     * @param stationDisplayScale 画布域桩号 → 世界投影米（blocks）比例；轴标/悬停用，绘图仍用画布域
     */
    public static ProfileChartInteraction.ControlInteraction renderInteractive(
            RoadProfileChartData chart,
            VerticalAlignmentProfileOverlay design,
            List<ProfileControlPoint> controls,
            int selectedPviIndex,
            int activePviIndex,
            double maxGradePercent,
            List<RoadProfileIntersection> intersections,
            int selectedIntersectionIndex,
            float chartHeight,
            int activeIntersectionDragIndex,
            ProfileChartInteraction.IntersectionDragTarget activeIntersectionDragTarget,
            FlatElevationProfileOverlay flatOverlay,
            List<ProfileChartInteraction.CurveHandle> curveHandles,
            int pendingPviIndex,
            float pendingClickX,
            float pendingClickY,
            int activeCurveHandlePvi,
            ProfileChartInteraction.CurveHandleSide activeCurveHandle,
            ProfileChartRenderMode mode,
            ProfileRenderCache renderCache,
            RoadVerticalMode verticalMode,
            RoadElevationBounds elevationBounds,
            RoadVerticalAlignment insertAlignment,
            boolean buildProfileStale,
            boolean showBuildProfileLine,
            Double playheadStation,
            double stationDisplayScale) {
        if (chart == null || !chart.canRenderChart()) {
            return new ProfileChartInteraction.ControlInteraction(
                selectedPviIndex, -1, null, null, false, false);
        }
        float width = ImGui.getContentRegionAvail().x;
        if (width < 40f) {
            return new ProfileChartInteraction.ControlInteraction(
                selectedPviIndex, activePviIndex, null, null, false, false);
        }
        ImVec2 origin = ImGui.getCursorScreenPos();
        ImDrawList drawList = ImGui.getWindowDrawList();
        ProfileChartLayout layout = ProfileChartLayout.fromOuterRect(
            origin.x, origin.y, width, chartHeight, mode);
        RoadProfilePlotRange computedRange = resolvePlotRange(
            renderCache, chart, design, controls, intersections, flatOverlay);
        boolean dragging = activePviIndex >= 0
            || activeIntersectionDragIndex >= 0
            || activeCurveHandlePvi >= 0;
        RoadProfilePlotRange range;
        if (dragging && frozenDragPlotRange != null
                && Math.abs(frozenDragPlotRange.totalStation() - computedRange.totalStation()) < 1e-6) {
            range = frozenDragPlotRange;
        } else {
            range = computedRange;
            frozenDragPlotRange = computedRange;
        }
        double displayScale = sanitizeStationDisplayScale(stationDisplayScale);
        drawBackground(drawList, layout);
        drawAxesAndGrid(drawList, layout, range, mode, displayScale);
        drawList.pushClipRect(
            layout.plotLeft() - 2f, layout.plotTop() - 2f,
            layout.plotRight() + 2f, layout.plotBottom() + 2f, true);
        try {
            if (mode == ProfileChartRenderMode.EDITOR) {
                drawCutFillShading(drawList, layout, range, chart, design, flatOverlay);
            }
            drawSeries(
                drawList, layout, range, chart, design, flatOverlay, mode,
                ProfileChartGuideSemantics.fromVerticalMode(verticalMode),
                buildProfileStale,
                showBuildProfileLine);
            if (mode == ProfileChartRenderMode.EDITOR) {
                drawWorldElevationBounds(drawList, layout, range, elevationBounds);
                drawInlineGradeLabels(drawList, controls, maxGradePercent, layout, range);
            }
            drawPlayhead(drawList, layout, range, playheadStation);
            drawRoadControlPoints(drawList, controls, selectedPviIndex, maxGradePercent, layout, range);
            drawRoadCurveHandles(
                drawList, controls, curveHandles,
                activeCurveHandlePvi, activeCurveHandle, layout, range);
            ProfileChartIntersectionSupport.drawIntersectionMarkers(
                drawList, intersections, selectedIntersectionIndex, layout,
                range.totalStation(), range.minElevation(), range.maxElevation(), mode);
        } finally {
            drawList.popClipRect();
        }
        ImGui.invisibleButton("##road_profile_control_surface", width, chartHeight);
        if (mode == ProfileChartRenderMode.EDITOR && !dragging && ImGui.isItemHovered()) {
            drawHoverCrosshairAndReadout(
                drawList, layout, range, chart, design, flatOverlay, displayScale);
        }

        return handleInteraction(
            chart, controls, intersections, layout, range, selectedPviIndex, activePviIndex,
            maxGradePercent,
            selectedIntersectionIndex, activeIntersectionDragIndex, activeIntersectionDragTarget,
            curveHandles, pendingPviIndex, pendingClickX, pendingClickY,
            activeCurveHandlePvi, activeCurveHandle, elevationBounds, insertAlignment,
            displayScale);
    }

    private static ProfileChartInteraction.ControlInteraction handleInteraction(
            RoadProfileChartData chart,
            List<ProfileControlPoint> controls,
            List<RoadProfileIntersection> intersections,
            ProfileChartLayout layout,
            RoadProfilePlotRange range,
            int selectedPviIndex,
            int activePviIndex,
            double maxGradePercent,
            int selectedIntersectionIndex,
            int activeIntersectionDragIndex,
            ProfileChartInteraction.IntersectionDragTarget activeIntersectionDragTarget,
            List<ProfileChartInteraction.CurveHandle> curveHandles,
            int pendingPviIndex,
            float pendingClickX,
            float pendingClickY,
            int activeCurveHandlePvi,
            ProfileChartInteraction.CurveHandleSide activeCurveHandle,
            RoadElevationBounds elevationBounds,
            RoadVerticalAlignment insertAlignment,
            double stationDisplayScale) {
        float mouseX = ImGui.getMousePosX();
        float mouseY = ImGui.getMousePosY();
        int selected = selectedPviIndex;
        int active = activePviIndex;
        int pending = pendingPviIndex;
        float pendingX = pendingClickX;
        float pendingY = pendingClickY;
        boolean started = false;
        boolean finished = false;
        Double elevation = null;
        Double roadStation = null;
        int hoveredIntersection = -1;
        int selectedIntersection = selectedIntersectionIndex;
        int activeIntersectionDrag = activeIntersectionDragIndex;
        ProfileChartInteraction.IntersectionDragTarget activeIntersectionTarget =
            activeIntersectionDragTarget != null
                ? activeIntersectionDragTarget
                : ProfileChartInteraction.IntersectionDragTarget.NONE;
        Double intersectionElevation = null;
        boolean intersectionStarted = false;
        boolean intersectionFinished = false;
        boolean addPointRequested = false;
        Double addPointRoadStation = null;
        Double addPointElevation = null;
        int contextMenuPvi = -1;
        int activeCurvePvi = activeCurveHandlePvi;
        ProfileChartInteraction.CurveHandleSide activeCurveSide =
            activeCurveHandle != null ? activeCurveHandle
                : ProfileChartInteraction.CurveHandleSide.NONE;
        Double draggedCurveLength = null;
        boolean curveHandleStarted = false;
        boolean curveHandleFinished = false;

        if (ImGui.isItemHovered()) {
            ProfileChartInteraction.IntersectionHit hoveredHit =
                ProfileChartHitTester.hitIntersection(
                    intersections, layout, range, mouseX, mouseY);
            if (hoveredHit != null) {
                hoveredIntersection = hoveredHit.index();
            }
            ProfileControlPoint hoveredPvi = ProfileChartHitTester.hitPvi(
                controls, layout, range, mouseX, mouseY,
                ProfileChartHitTester.DEFAULT_PVI_HIT_RADIUS_PX);
            if (hoveredPvi != null && active < 0 && activeCurvePvi < 0 && activeIntersectionDrag < 0) {
                ProfileChartInteractionTooltips.renderPviHover(
                    hoveredPvi, maxGradePercent, stationDisplayScale);
            }
            updateHoverCursor(
                controls, curveHandles, layout, range, mouseX, mouseY,
                active, activeIntersectionDrag, activeCurvePvi);
        }

        if (activeCurvePvi >= 0 && ImGui.isMouseDown(0) && ImGui.isItemActive()) {
            ProfileControlPoint pvi = findControlPoint(controls, activeCurvePvi);
            if (pvi != null) {
                double handleStation = layout.stationAtMouseX(mouseX, range.totalStation());
                double halfLength = Math.abs(pvi.roadStation() - handleStation);
                draggedCurveLength = Math.max(0.0, halfLength * 2.0);
            }
        }
        if (activeCurvePvi >= 0 && ImGui.isMouseReleased(0)) {
            curveHandleFinished = true;
            activeCurvePvi = -1;
            activeCurveSide = ProfileChartInteraction.CurveHandleSide.NONE;
        }

        if (activeCurvePvi < 0 && activeIntersectionDrag < 0 && active < 0
                && ImGui.isItemHovered() && ImGui.isMouseDoubleClicked(0)) {
            ProfileChartHitTester.CurveHandleHit curveHit = ProfileChartHitTester.hitCurveHandle(
                curveHandles, layout, range, mouseX, mouseY,
                ProfileChartHitTester.DEFAULT_CURVE_HANDLE_HIT_RADIUS_PX);
            ProfileChartInteraction.IntersectionHit intersectionHit =
                ProfileChartHitTester.hitIntersection(intersections, layout, range, mouseX, mouseY);
            int nearest = ProfileChartHitTester.hitPviIndex(
                controls, layout, range, mouseX, mouseY,
                ProfileChartHitTester.DEFAULT_PVI_HIT_RADIUS_PX);
            if (nearest < 0 && curveHit == null
                    && (intersectionHit == null
                        || intersectionHit.target()
                            == ProfileChartInteraction.IntersectionDragTarget.NONE)) {
                double insertStation = layout.stationAtMouseX(mouseX, range.totalStation());
                if (VerticalProfileControlPoints.canInsertAt(
                        insertAlignment, insertStation, range.totalStation())) {
                    addPointRequested = true;
                    addPointRoadStation = insertStation;
                    addPointElevation = clampElevation(
                        layout.elevationAtMouseY(mouseY, range.minElevation(), range.maxElevation()),
                        elevationBounds);
                }
                pending = -1;
            }
        }

        if (activeCurvePvi < 0 && activeIntersectionDrag < 0 && active < 0
                && ImGui.isItemHovered() && ImGui.isMouseClicked(1)) {
            ProfileControlPoint point = ProfileChartHitTester.hitPvi(
                controls, layout, range, mouseX, mouseY,
                ProfileChartHitTester.DEFAULT_PVI_HIT_RADIUS_PX);
            if (point == null) {
                var crossing = ProfileChartHitTester.hitIntersection(intersections, layout, range, mouseX, mouseY);
                if (crossing != null && crossing.index() >= 0 && crossing.index() < intersections.size()
                        && crossing.target() != ProfileChartInteraction.IntersectionDragTarget.OTHER) {
                    double station = intersections.get(crossing.index()).roadStation();
                    point = controls.stream().filter(p -> Math.abs(p.roadStation() - station) < 1e-6)
                        .findFirst().orElse(null);
                }
            }
            if (ProfileChartHitTester.canOpenPviContextMenu(point)) {
                contextMenuPvi = point.pviIndex();
                ImGui.openPopup("##road_profile_pvi_context");
            }
        }

        if (activeCurvePvi < 0 && activeIntersectionDrag < 0 && active < 0
                && ImGui.isItemHovered() && ImGui.isMouseClicked(0)) {
            ProfileChartInteraction.IntersectionHit hit =
                ProfileChartHitTester.hitIntersection(intersections, layout, range, mouseX, mouseY);
            ProfileChartHitTester.CurveHandleHit curveHit = ProfileChartHitTester.hitCurveHandle(
                curveHandles, layout, range, mouseX, mouseY,
                ProfileChartHitTester.DEFAULT_CURVE_HANDLE_HIT_RADIUS_PX);
            int nearest = ProfileChartHitTester.hitPviIndex(
                controls, layout, range, mouseX, mouseY,
                ProfileChartHitTester.DEFAULT_PVI_HIT_RADIUS_PX);
            if (curveHit != null) {
                activeCurvePvi = curveHit.pviIndex();
                activeCurveSide = curveHit.side();
                curveHandleStarted = true;
                selected = curveHit.pviIndex();
                selectedIntersection = -1;
                pending = -1;
            } else if (hit != null && hit.target()
                    != ProfileChartInteraction.IntersectionDragTarget.NONE) {
                activeIntersectionDrag = hit.index();
                activeIntersectionTarget = hit.target();
                selectedIntersection = hit.index();
                intersectionStarted = true;
                selected = -1;
                pending = -1;
            } else if (nearest >= 0 && isEditable(controls, nearest)) {
                selected = nearest;
                pending = nearest;
                pendingX = mouseX;
                pendingY = mouseY;
                selectedIntersection = -1;
            } else if (nearest >= 0) {
                selected = nearest;
                pending = -1;
                selectedIntersection = -1;
            } else if (hit != null) {
                selectedIntersection = hit.index();
                selected = -1;
                pending = -1;
            } else {
                selected = -1;
                pending = -1;
                selectedIntersection = -1;
            }
        }

        if (pending >= 0 && active < 0 && activeCurvePvi < 0
                && ImGui.isMouseDown(0) && ImGui.isItemActive()) {
            double dx = mouseX - pendingX;
            double dy = mouseY - pendingY;
            if (dx * dx + dy * dy >= DRAG_THRESHOLD_PX * DRAG_THRESHOLD_PX
                    && isEditable(controls, pending)) {
                active = pending;
                started = true;
            }
        }
        if (pending >= 0 && active < 0 && ImGui.isMouseReleased(0)) {
            pending = -1;
        }

        if (activeIntersectionDrag >= 0 && ImGui.isMouseDown(0) && ImGui.isItemActive()) {
            intersectionElevation = clampElevation(
                layout.elevationAtMouseY(mouseY, range.minElevation(), range.maxElevation()),
                elevationBounds);
        }
        if (activeIntersectionDrag >= 0 && ImGui.isMouseReleased(0)) {
            intersectionFinished = true;
            activeIntersectionDrag = -1;
            activeIntersectionTarget =
                ProfileChartInteraction.IntersectionDragTarget.NONE;
        }
        if (active >= 0 && ImGui.isMouseDown(0) && ImGui.isItemActive()) {
            ProfileControlPoint activePoint = findControlPoint(controls, active);
            if (activePoint != null && activePoint.elevationEditable()) {
                elevation = clampElevation(
                    layout.elevationAtMouseY(mouseY, range.minElevation(), range.maxElevation()),
                    elevationBounds);
                boolean shiftDrag = ImGui.getIO().getKeyShift();
                if (activePoint.role() == ProfilePointRole.START_ENDPOINT
                        || activePoint.role() == ProfilePointRole.LOOP_SEAM_START) {
                    roadStation = 0.0;
                } else if (activePoint.role() == ProfilePointRole.END_ENDPOINT
                        || activePoint.role() == ProfilePointRole.LOOP_SEAM_END) {
                    roadStation = range.totalStation();
                } else if (shiftDrag && !activePoint.sharedJunction()) {
                    roadStation = layout.stationAtMouseX(mouseX, range.totalStation());
                } else {
                    roadStation = activePoint.roadStation();
                }
            }
        }
        if (active >= 0 && ImGui.isMouseReleased(0)) {
            finished = true;
            active = -1;
            pending = -1;
        }
        return new ProfileChartInteraction.ControlInteraction(
            selected, active, elevation, roadStation, started, finished,
            hoveredIntersection, selectedIntersection,
            activeIntersectionDrag, activeIntersectionTarget, intersectionElevation,
            intersectionStarted, intersectionFinished,
            addPointRequested, addPointRoadStation, addPointElevation, contextMenuPvi,
            pending, pendingX, pendingY, activeCurvePvi, activeCurveSide, draggedCurveLength,
            curveHandleStarted, curveHandleFinished);
    }

    private static Double clampElevation(Double elevation, RoadElevationBounds bounds) {
        if (elevation == null || bounds == null) {
            return elevation;
        }
        return bounds.clamp(elevation);
    }

    private static void drawWorldElevationBounds(
            ImDrawList drawList,
            ProfileChartLayout layout,
            RoadProfilePlotRange range,
            RoadElevationBounds bounds) {
        if (bounds == null) {
            return;
        }
        double span = Math.max(1.0, range.maxElevation() - range.minElevation());
        double margin = Math.max(8.0, span * 0.06);
        if (range.maxElevation() >= bounds.maxY() - margin) {
            drawWorldBoundLine(drawList, layout, range, bounds.maxY());
        }
        if (range.minElevation() <= bounds.minY() + margin) {
            drawWorldBoundLine(drawList, layout, range, bounds.minY());
        }
    }

    private static void drawWorldBoundLine(
            ImDrawList drawList,
            ProfileChartLayout layout,
            RoadProfilePlotRange range,
            double elevation) {
        float y = layout.plotY(elevation, range.minElevation(), range.maxElevation());
        if (y < layout.plotTop() - 2f || y > layout.plotBottom() + 2f) {
            return;
        }
        drawDashedLine(
            drawList, layout.plotLeft(), y, layout.plotRight(), y, COLOR_WORLD_BOUND, 1.2f);
        String label = String.format("Y=%.0f", elevation);
        drawList.addText(layout.plotRight() + AXIS_LABEL_PAD, y - 6f, COLOR_WORLD_BOUND, label);
    }

    static RoadProfilePlotRange plotRange(
            RoadProfileChartData chart,
            VerticalAlignmentProfileOverlay design,
            List<ProfileControlPoint> controls,
            List<RoadProfileIntersection> intersections,
            FlatElevationProfileOverlay flatOverlay) {
        ElevationBounds bounds = mergeBounds(
            staticChartBounds(chart, flatOverlay),
            dynamicLayerBounds(design, controls, intersections));
        return toPlotRange(chart.totalStation(), bounds);
    }

    public static RoadProfilePlotRange resolvePlotRange(
            ProfileRenderCache cache,
            RoadProfileChartData chart,
            VerticalAlignmentProfileOverlay design,
            List<ProfileControlPoint> controls,
            List<RoadProfileIntersection> intersections,
            FlatElevationProfileOverlay flatOverlay) {
        if (cache == null || chart == null || !chart.hasProfileData()) {
            return plotRange(chart, design, controls, intersections, flatOverlay);
        }
        ElevationBounds dynamic = dynamicLayerBounds(design, controls, intersections);
        if (dynamic == null) {
            return cache.staticPlotRange();
        }
        ElevationBounds merged = mergeBounds(cache.staticRawBounds(), dynamic);
        RoadProfilePlotRange expanded = toPlotRange(cache.totalStation(), merged);
        if (expanded.minElevation() >= cache.staticPlotRange().minElevation()
                && expanded.maxElevation() <= cache.staticPlotRange().maxElevation()) {
            return cache.staticPlotRange();
        }
        return expanded;
    }

    record ElevationBounds(double min, double max) { }

    static ElevationBounds staticChartBounds(
            RoadProfileChartData chart,
            FlatElevationProfileOverlay flatOverlay) {
        if (chart == null) {
            return null;
        }
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        min = extendMin(min, chart.groundElevations());
        max = extendMax(max, chart.groundElevations());
        min = extendMin(min, chart.previewElevations());
        max = extendMax(max, chart.previewElevations());
        min = extendMin(min, chart.buildElevations());
        max = extendMax(max, chart.buildElevations());
        if (chart.hasBuildSamples()) {
            for (BuildHeightSample sample : chart.buildSamples()) {
                min = Math.min(min, sample.buildY());
                max = Math.max(max, sample.buildY());
            }
        }
        min = extendMin(min, chart.guideElevations());
        max = extendMax(max, chart.guideElevations());
        if (chart.hasWaterElevations()) {
            min = extendMin(min, chart.waterElevations());
            max = extendMax(max, chart.waterElevations());
        }
        if (flatOverlay != null) {
            if (flatOverlay.showCurrent()) {
                min = Math.min(min, flatOverlay.currentElevation());
                max = Math.max(max, flatOverlay.currentElevation());
            }
            if (flatOverlay.showSuggested()) {
                min = Math.min(min, flatOverlay.suggestedElevation());
                max = Math.max(max, flatOverlay.suggestedElevation());
            }
        }
        return finiteBounds(min, max);
    }

    private static ElevationBounds dynamicLayerBounds(
            VerticalAlignmentProfileOverlay design,
            List<ProfileControlPoint> controls,
            List<RoadProfileIntersection> intersections) {
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        if (design != null) {
            min = extendMin(min, design.elevations());
            max = extendMax(max, design.elevations());
        }
        if (controls != null) {
            for (ProfileControlPoint point : controls) {
                min = Math.min(min, point.elevation());
                max = Math.max(max, point.elevation());
            }
        }
        if (intersections != null) {
            for (RoadProfileIntersection intersection : intersections) {
                min = Math.min(min, intersection.currentRoadElevation());
                min = Math.min(min, intersection.otherRoadElevation());
                max = Math.max(max, intersection.currentRoadElevation());
                max = Math.max(max, intersection.otherRoadElevation());
            }
        }
        return finiteBounds(min, max);
    }

    private static ElevationBounds mergeBounds(ElevationBounds left, ElevationBounds right) {
        if (left == null && right == null) {
            return new ElevationBounds(62.0, 66.0);
        }
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return new ElevationBounds(
            Math.min(left.min(), right.min()),
            Math.max(left.max(), right.max()));
    }

    private static ElevationBounds finiteBounds(double min, double max) {
        if (!Double.isFinite(min) || !Double.isFinite(max)) {
            return null;
        }
        return new ElevationBounds(min, max);
    }

    static RoadProfilePlotRange toPlotRange(double totalStation, ElevationBounds bounds) {
        ElevationBounds resolved = bounds != null ? bounds : new ElevationBounds(62.0, 66.0);
        double margin = ProfileElevationTicks.displayMargin(resolved.min(), resolved.max());
        return new RoadProfilePlotRange(
            totalStation,
            Math.floor(resolved.min() - margin),
            Math.ceil(resolved.max() + margin));
    }

    private static double extendMin(double min, List<Double> values) {
        if (values == null) {
            return min;
        }
        for (Double value : values) {
            if (value == null || !Double.isFinite(value)) {
                continue;
            }
            min = Math.min(min, value);
        }
        return min;
    }

    private static double extendMax(double max, List<Double> values) {
        if (values == null) {
            return max;
        }
        for (Double value : values) {
            if (value == null || !Double.isFinite(value)) {
                continue;
            }
            max = Math.max(max, value);
        }
        return max;
    }

    private static void drawWaterCrossingMarkers(
            ImDrawList drawList,
            ProfileChartLayout layout,
            RoadProfilePlotRange range,
            RoadProfileChartData chart) {
        if (chart.waterCrossings() == null || chart.waterCrossings().isEmpty()) {
            return;
        }
        float bottom = layout.plotBottom();
        for (WaterCrossingChartMarker marker : chart.waterCrossings()) {
            float x0 = layout.plotX(marker.startStation(), range.totalStation());
            float x1 = layout.plotX(marker.endStation(), range.totalStation());
            int color = crossingMarkerColor(marker.strategy());
            drawList.addRectFilled(x0, bottom - 6f, x1, bottom - 1f, color);
        }
    }

    private static void drawConstructionRunMarkers(
            ImDrawList drawList,
            ProfileChartLayout layout,
            RoadProfilePlotRange range,
            RoadProfileChartData chart) {
        if (chart.constructionRuns() == null || chart.constructionRuns().isEmpty()) {
            return;
        }
        float bottom = layout.plotBottom();
        for (ConstructionRunChartMarker marker : chart.constructionRuns()) {
            float x0 = layout.plotX(marker.startStation(), range.totalStation());
            float x1 = layout.plotX(marker.endStation(), range.totalStation());
            int color = constructionRunColor(marker.type());
            if (color == 0) {
                continue;
            }
            drawList.addRectFilled(x0, bottom - 6f, x1, bottom - 1f, color);
        }
    }

    private static int crossingMarkerColor(
            com.plot.plugin.road.pipeline.profile.environment.WaterCrossingStrategy strategy) {
        return switch (strategy) {
            case CAUSEWAY -> 0x66FFE066;
            case BRIDGE, LONG_BRIDGE -> 0x66FF9966;
            case TUNNEL_CANDIDATE -> 0x66CC99FF;
        };
    }

    private static int constructionRunColor(com.plot.plugin.road.RoadConstructionType type) {
        return switch (type) {
            case BRIDGE, BRIDGE_ABUTMENT -> 0x66FF9966;
            case TUNNEL, TUNNEL_PORTAL -> 0x66CC99FF;
            default -> 0x00000000;
        };
    }

    private static void drawBackground(ImDrawList drawList, ProfileChartLayout layout) {
        drawList.addRectFilled(
            layout.outerLeft(), layout.outerTop(),
            layout.outerRight(), layout.outerBottom(), COLOR_BG);
        // 与下方 Child 面板边框同色（主题 Border），避免 PANEL_BORDER 偏淡。
        drawList.addRect(
            layout.outerLeft(), layout.outerTop(),
            layout.outerRight(), layout.outerBottom(),
            ImGui.getColorU32(ImGuiCol.Border),
            0f,
            0,
            1f);
    }

    private static void drawPlayhead(
            ImDrawList drawList,
            ProfileChartLayout layout,
            RoadProfilePlotRange range,
            Double playheadStation) {
        if (playheadStation == null || !Double.isFinite(playheadStation) || range.totalStation() <= 1e-9) {
            return;
        }
        double clamped = Math.max(0.0, Math.min(range.totalStation(), playheadStation));
        float x = layout.plotX(clamped, range.totalStation());
        drawList.addLine(x, layout.plotTop(), x, layout.plotBottom(), COLOR_PLAYHEAD, 1.6f);
        drawList.addCircleFilled(x, layout.plotTop() + 4f, 3.5f, COLOR_PLAYHEAD);
    }

    private static final float AXIS_LABEL_PAD = 6f;
    private static final float AXIS_LABEL_LINE_OFFSET = 6f;
    private static final int COLOR_DIRECTION = 0xFF88C8FF;
    private static final float DIRECTION_ARROW_SIZE = 7f;

    private static void drawAxesAndGrid(
            ImDrawList drawList,
            ProfileChartLayout layout,
            RoadProfilePlotRange range,
            ProfileChartRenderMode mode,
            double stationDisplayScale) {
        List<Double> ticks = ProfileElevationTicks.elevationTicks(
            range.minElevation(), range.maxElevation());
        if (mode.maxElevationTicks() < Integer.MAX_VALUE && mode.maxElevationTicks() > 0) {
            ticks = subsampleTicks(ticks, mode.maxElevationTicks());
        } else if (mode.maxElevationTicks() == 0) {
            ticks = subsampleTicks(ticks, 3);
        }
        for (double tick : ticks) {
            float y = layout.plotY(tick, range.minElevation(), range.maxElevation());
            drawList.addLine(
                layout.plotLeft(), y, layout.plotRight(), y, COLOR_GRID, 1f);
            if (mode.showElevationAxisLabels()) {
                String label = String.format("%.0f", tick);
                float textWidth = ImGui.calcTextSize(label).x;
                float textY = y - AXIS_LABEL_LINE_OFFSET;
                drawList.addText(
                    layout.plotLeft() - AXIS_LABEL_PAD - textWidth, textY, COLOR_LABEL, label);
                if (mode != ProfileChartRenderMode.EDITOR) {
                    drawList.addText(layout.plotRight() + AXIS_LABEL_PAD, textY, COLOR_LABEL, label);
                }
            }
        }
        List<Double> stationTicks = ProfileElevationTicks.stationTicks(
            range.totalStation(), mode.maxStationTicks());
        if (mode.showStationAxisLabels()) {
            double scale = sanitizeStationDisplayScale(stationDisplayScale);
            float stationLabelY = layout.plotBottom() + 4f;
            for (int i = 0; i < stationTicks.size(); i++) {
                double station = stationTicks.get(i);
                // 绘图用画布域；轴标换算为世界投影米，与顶栏路长 / scrub 一致。
                String label = RoadStationing.format(
                    station * scale, RoadStationFormat.DISTANCE_METERS);
                float textWidth = ImGui.calcTextSize(label).x;
                float x;
                if (i == 0) {
                    x = layout.plotLeft();
                } else if (i == stationTicks.size() - 1) {
                    x = layout.plotRight() - textWidth;
                } else {
                    x = layout.plotX(station, range.totalStation()) - textWidth * 0.5f;
                }
                drawList.addText(x, stationLabelY, COLOR_LABEL, label);
            }
        }
        drawTravelDirectionCue(drawList, layout, mode);
    }

    static double sanitizeStationDisplayScale(double stationDisplayScale) {
        if (!Double.isFinite(stationDisplayScale) || stationDisplayScale <= 1e-9) {
            return 1.0;
        }
        return stationDisplayScale;
    }

    /**
     * 桩号轴从左（起点）到右（终点）增大；用起终点文案 + 右指箭头标明设计前进方向。
     */
    private static void drawTravelDirectionCue(
            ImDrawList drawList,
            ProfileChartLayout layout,
            ProfileChartRenderMode mode) {
        if (mode == ProfileChartRenderMode.EDITOR) {
            String start = PlotI18n.tr("plugin.road.profile_direction_start");
            String end = PlotI18n.tr("plugin.road.profile_direction_end");
            // 起终点标在绘图区底边内侧；右端箭头表示桩号增大 / 设计前进方向。
            float cueY = layout.plotBottom() - 14f;
            drawList.addText(layout.plotLeft() + 2f, cueY, COLOR_DIRECTION, start);
            float endWidth = ImGui.calcTextSize(end).x;
            float endX = layout.plotRight() - endWidth - DIRECTION_ARROW_SIZE - 6f;
            drawList.addText(endX, cueY, COLOR_DIRECTION, end);
            drawRightArrow(
                drawList,
                layout.plotRight() - 4f,
                cueY + ImGui.getTextLineHeight() * 0.5f,
                DIRECTION_ARROW_SIZE,
                COLOR_DIRECTION);
            return;
        }
        // 缩略图：仅在右下角放一个小箭头。
        drawRightArrow(
            drawList,
            layout.plotRight() - 3f,
            layout.plotBottom() - 4f,
            5f,
            COLOR_DIRECTION);
    }

    private static void drawRightArrow(
            ImDrawList drawList,
            float tipX,
            float tipY,
            float size,
            int color) {
        drawList.addTriangleFilled(
            tipX,
            tipY,
            tipX - size,
            tipY - size * 0.55f,
            tipX - size,
            tipY + size * 0.55f,
            color);
    }

    private static List<Double> subsampleTicks(List<Double> ticks, int maxCount) {
        if (ticks == null || ticks.size() <= maxCount || maxCount <= 0) {
            return ticks;
        }
        if (maxCount == 1) {
            return List.of(ticks.getFirst());
        }
        List<Double> sampled = new java.util.ArrayList<>(maxCount);
        for (int i = 0; i < maxCount; i++) {
            int index = (int) Math.round(i * (ticks.size() - 1) / (double) (maxCount - 1));
            sampled.add(ticks.get(index));
        }
        return sampled;
    }

    private static void drawSeries(
            ImDrawList drawList,
            ProfileChartLayout layout,
            RoadProfilePlotRange range,
            RoadProfileChartData chart,
            VerticalAlignmentProfileOverlay design,
            FlatElevationProfileOverlay flatOverlay,
            ProfileChartRenderMode mode,
            ProfileChartGuideSemantics guideSemantics,
            boolean buildProfileStale,
            boolean showBuildProfileLine) {
        drawPolyline(
            drawList, layout, range, chart.stations(), chart.groundElevations(),
            COLOR_GROUND, mode.groundLineWidth(), false);
        if (chart.hasWaterElevations()) {
            drawPolyline(
                drawList,
                layout,
                range,
                chart.stations(),
                chart.waterElevations(),
                ProfileChartSeriesStyle.WATER_SURFACE,
                1.8f,
                true);
        }
        drawWaterCrossingMarkers(drawList, layout, range, chart);
        drawConstructionRunMarkers(drawList, layout, range, chart);
        if (mode.showGuideLine()
                && guideSemantics != ProfileChartGuideSemantics.NONE
                && !chart.guideElevations().isEmpty()) {
            drawPolyline(
                drawList,
                layout,
                range,
                chart.stations(),
                chart.guideElevations(),
                ProfileChartSeriesStyle.guideLineColor(guideSemantics),
                mode.guideLineWidth(),
                true);
        }
        // 绿色设计线仅来自玩家 VA overlay（编辑器）；不再用求解器 previewElevations 冒充设计线。
        if (showBuildProfileLine) {
            int buildColor = buildProfileStale ? COLOR_BUILD_STALE : COLOR_BUILD;
            float buildThickness = mode == ProfileChartRenderMode.EDITOR
                ? Math.max(1.8f, mode.roadLineWidth())
                : Math.max(1.2f, mode.roadLineWidth() - 0.4f);
            if (mode == ProfileChartRenderMode.EDITOR && chart.hasBuildSamples()) {
                drawBuildStairStep(
                    drawList,
                    layout,
                    range,
                    chart.buildSamples(),
                    buildColor,
                    buildThickness,
                    buildProfileStale);
            } else if (chart.buildElevations() != null && !chart.buildElevations().isEmpty()) {
                drawPolyline(
                    drawList, layout, range, chart.stations(), chart.buildElevations(),
                    buildColor, buildThickness, buildProfileStale);
            }
        }
        if (design != null && !design.isEmpty()) {
            drawPolyline(
                drawList, layout, range, design.stations(), design.elevations(),
                COLOR_DESIGN, mode.designLineWidth(), false);
        }
        if (flatOverlay != null && flatOverlay.showCurrent()) {
            float y = layout.plotY(flatOverlay.currentElevation(), range.minElevation(), range.maxElevation());
            drawList.addLine(layout.plotLeft(), y, layout.plotRight(), y, 0xFF66D9EF, 1.8f);
        }
        if (flatOverlay != null && flatOverlay.showSuggested()) {
            float y = layout.plotY(flatOverlay.suggestedElevation(), range.minElevation(), range.maxElevation());
            drawList.addLine(layout.plotLeft(), y, layout.plotRight(), y, 0xFFFFB84D, 1.8f);
        }
    }

    private static void drawBuildStairStep(
            ImDrawList drawList,
            ProfileChartLayout layout,
            RoadProfilePlotRange range,
            List<BuildHeightSample> samples,
            int color,
            float thickness,
            boolean dashed) {
        if (samples == null || samples.size() < 2) {
            return;
        }
        for (int i = 0; i < samples.size() - 1; i++) {
            BuildHeightSample current = samples.get(i);
            BuildHeightSample next = samples.get(i + 1);
            float x0 = layout.plotX(current.station(), range.totalStation());
            float y0 = layout.plotY(current.buildY(), range.minElevation(), range.maxElevation());
            float x1 = layout.plotX(next.station(), range.totalStation());
            float y1 = layout.plotY(next.buildY(), range.minElevation(), range.maxElevation());
            if (dashed) {
                drawDashedLine(drawList, x0, y0, x1, y0, color, thickness);
            } else {
                drawList.addLine(x0, y0, x1, y0, color, thickness);
            }
            if (next.buildY() != current.buildY()) {
                if (dashed) {
                    drawDashedLine(drawList, x1, y0, x1, y1, color, thickness);
                } else {
                    drawList.addLine(x1, y0, x1, y1, color, thickness);
                }
            }
        }
    }

    private static void drawPolyline(
            ImDrawList drawList,
            ProfileChartLayout layout,
            RoadProfilePlotRange range,
            List<Double> stations,
            List<Double> elevations,
            int color,
            float thickness,
            boolean dashed) {
        if (stations.size() < 2 || elevations.size() != stations.size()) {
            return;
        }
        for (int i = 1; i < stations.size(); i++) {
            Double start = elevations.get(i - 1);
            Double end = elevations.get(i);
            if (start == null || end == null || !Double.isFinite(start) || !Double.isFinite(end)) {
                continue;
            }
            float x0 = layout.plotX(stations.get(i - 1), range.totalStation());
            float y0 = layout.plotY(start, range.minElevation(), range.maxElevation());
            float x1 = layout.plotX(stations.get(i), range.totalStation());
            float y1 = layout.plotY(end, range.minElevation(), range.maxElevation());
            if (dashed) {
                drawDashedLine(drawList, x0, y0, x1, y1, color, thickness);
            } else {
                drawList.addLine(x0, y0, x1, y1, color, thickness);
            }
        }
    }

    private static void drawDashedLine(
            ImDrawList drawList,
            float x0,
            float y0,
            float x1,
            float y1,
            int color,
            float thickness) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float length = (float) Math.hypot(dx, dy);
        if (length <= 1e-3f) {
            return;
        }
        float ux = dx / length;
        float uy = dy / length;
        float traveled = 0f;
        boolean drawing = true;
        while (traveled < length) {
            float segment = drawing ? DASH_LENGTH : DASH_GAP;
            float next = Math.min(length, traveled + segment);
            if (drawing) {
                float sx = x0 + ux * traveled;
                float sy = y0 + uy * traveled;
                float ex = x0 + ux * next;
                float ey = y0 + uy * next;
                drawList.addLine(sx, sy, ex, ey, color, thickness);
            }
            traveled = next;
            drawing = !drawing;
        }
    }

    private static void drawRoadControlPoints(
            ImDrawList drawList,
            List<ProfileControlPoint> controls,
            int selected,
            double maxGradePercent,
            ProfileChartLayout layout,
            RoadProfilePlotRange range) {
        if (controls == null) {
            return;
        }
        for (ProfileControlPoint point : controls) {
            float x = layout.plotX(point.roadStation(), range.totalStation());
            float y = layout.plotY(point.elevation(), range.minElevation(), range.maxElevation());
            boolean invalid = VerticalProfileControlPoints.exceedsGradeLimit(point, maxGradePercent);
            boolean junctionFixed = point.role() == ProfilePointRole.JUNCTION_FIXED;
            boolean userLocked = point.role() == ProfilePointRole.USER_LOCKED;
            int color = invalid ? COLOR_CONTROL_INVALID : COLOR_CONTROL;
            if (point.pviIndex() == selected) {
                color = COLOR_CONTROL_SELECTED;
            }
            float radius = point.endpoint() ? 6.5f : junctionFixed ? 3.5f : 4.5f;
            if (point.endpoint()) {
                color = point.pviIndex() == selected ? COLOR_CONTROL_SELECTED : COLOR_ENDPOINT;
            } else if (junctionFixed) {
                color = point.pviIndex() == selected ? COLOR_CONTROL_SELECTED : COLOR_JUNCTION_FIXED;
            } else if (userLocked) {
                color = point.pviIndex() == selected ? COLOR_CONTROL_SELECTED : COLOR_USER_LOCKED;
            }
            if (junctionFixed) {
                drawList.addRectFilled(x - radius, y - radius, x + radius, y + radius, color);
            } else {
                drawList.addCircleFilled(x, y, radius, color);
            }
            drawList.addCircle(x, y, radius + 1.2f, COLOR_BG, 12, 1.2f);
            if (userLocked && !junctionFixed) {
                drawList.addCircle(x, y, radius + 2.4f, COLOR_USER_LOCKED, 12, 1.6f);
            }
        }
    }

    private static void drawRoadCurveHandles(
            ImDrawList drawList,
            List<ProfileControlPoint> controls,
            List<ProfileChartInteraction.CurveHandle> handles,
            int activePvi,
            ProfileChartInteraction.CurveHandleSide activeSide,
            ProfileChartLayout layout,
            RoadProfilePlotRange range) {
        if (handles == null || handles.isEmpty()) {
            return;
        }
        int sourcePvi = handles.getFirst().pviIndex();
        ProfileControlPoint pvi = findControlPoint(controls, sourcePvi);
        if (pvi == null) {
            return;
        }
        float pviX = layout.plotX(pvi.roadStation(), range.totalStation());
        float pviY = layout.plotY(pvi.elevation(), range.minElevation(), range.maxElevation());
        for (ProfileChartInteraction.CurveHandle handle : handles) {
            float x = layout.plotX(handle.localDistance(), range.totalStation());
            float y = layout.plotY(handle.elevation(), range.minElevation(), range.maxElevation());
            boolean active = handle.pviIndex() == activePvi
                && ((handle.leftSide() && activeSide == ProfileChartInteraction.CurveHandleSide.LEFT)
                    || (!handle.leftSide() && activeSide == ProfileChartInteraction.CurveHandleSide.RIGHT));
            int color = active ? COLOR_CURVE_HANDLE_SELECTED : COLOR_CURVE_HANDLE;
            // 只画 PVI → 手柄切线；左右手柄之间的水平弦语义弱，不再绘制。
            drawList.addLine(pviX, pviY, x, y, color, 1.2f);
            drawList.addRectFilled(x - 3f, y - 3f, x + 3f, y + 3f, color);
        }
        if (activePvi < 0) {
            drawList.addCircle(pviX, pviY, 7f, COLOR_CURVE_HANDLE, 16, 1.4f);
        }
    }

    private static ProfileControlPoint findControlPoint(List<ProfileControlPoint> controls, int index) {
        if (controls == null) {
            return null;
        }
        for (ProfileControlPoint point : controls) {
            if (point.pviIndex() == index) {
                return point;
            }
        }
        return null;
    }

    private static boolean isEditable(List<ProfileControlPoint> controls, int index) {
        ProfileControlPoint point = findControlPoint(controls, index);
        return point != null && point.elevationEditable();
    }

    private static void updateHoverCursor(
            List<ProfileControlPoint> controls,
            List<ProfileChartInteraction.CurveHandle> curveHandles,
            ProfileChartLayout layout,
            RoadProfilePlotRange range,
            float mouseX,
            float mouseY,
            int activePvi,
            int activeIntersectionDrag,
            int activeCurveHandlePvi) {
        if (activePvi >= 0 || activeIntersectionDrag >= 0 || activeCurveHandlePvi >= 0) {
            return;
        }
        ProfileChartHitTester.CurveHandleHit curveHit = ProfileChartHitTester.hitCurveHandle(
            curveHandles, layout, range, mouseX, mouseY,
            ProfileChartHitTester.DEFAULT_CURVE_HANDLE_HIT_RADIUS_PX);
        if (curveHit != null) {
            ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
            return;
        }
        ProfileControlPoint hovered = findHoveredControl(controls, layout, range, mouseX, mouseY);
        if (hovered != null && hovered.endpoint() && hovered.elevationEditable()) {
            ImGui.setMouseCursor(ImGuiMouseCursor.ResizeNS);
        }
    }

    private static void drawCutFillShading(
            ImDrawList drawList,
            ProfileChartLayout layout,
            RoadProfilePlotRange range,
            RoadProfileChartData chart,
            VerticalAlignmentProfileOverlay design,
            FlatElevationProfileOverlay flatOverlay) {
        if (chart == null || chart.stations() == null || chart.groundElevations() == null
                || chart.stations().size() < 2
                || chart.stations().size() != chart.groundElevations().size()) {
            return;
        }
        boolean hasDesign = design != null && !design.isEmpty();
        boolean hasFlat = !hasDesign && flatOverlay != null && flatOverlay.showCurrent();
        if (!hasDesign && !hasFlat) {
            return;
        }
        List<Double> stations = chart.stations();
        List<Double> grounds = chart.groundElevations();
        for (int i = 1; i < stations.size(); i++) {
            Double g0 = grounds.get(i - 1);
            Double g1 = grounds.get(i);
            if (g0 == null || g1 == null || !Double.isFinite(g0) || !Double.isFinite(g1)) {
                continue;
            }
            double s0 = stations.get(i - 1);
            double s1 = stations.get(i);
            double d0 = hasDesign
                ? interpolateSeries(design.stations(), design.elevations(), s0)
                : flatOverlay.currentElevation();
            double d1 = hasDesign
                ? interpolateSeries(design.stations(), design.elevations(), s1)
                : flatOverlay.currentElevation();
            if (!Double.isFinite(d0) || !Double.isFinite(d1)) {
                continue;
            }
            double avgDelta = ((d0 - g0) + (d1 - g1)) * 0.5;
            if (Math.abs(avgDelta) < 0.15) {
                continue;
            }
            int color = avgDelta > 0.0 ? COLOR_FILL_SHADE : COLOR_CUT_SHADE;
            float x0 = layout.plotX(s0, range.totalStation());
            float x1 = layout.plotX(s1, range.totalStation());
            float gy0 = layout.plotY(g0, range.minElevation(), range.maxElevation());
            float gy1 = layout.plotY(g1, range.minElevation(), range.maxElevation());
            float dy0 = layout.plotY(d0, range.minElevation(), range.maxElevation());
            float dy1 = layout.plotY(d1, range.minElevation(), range.maxElevation());
            drawList.addQuadFilled(x0, gy0, x1, gy1, x1, dy1, x0, dy0, color);
        }
    }

    private static void drawInlineGradeLabels(
            ImDrawList drawList,
            List<ProfileControlPoint> controls,
            double maxGradePercent,
            ProfileChartLayout layout,
            RoadProfilePlotRange range) {
        if (controls == null || controls.size() < 2) {
            return;
        }
        for (int i = 0; i < controls.size() - 1; i++) {
            ProfileControlPoint a = controls.get(i);
            ProfileControlPoint b = controls.get(i + 1);
            double ds = b.roadStation() - a.roadStation();
            if (ds <= 1e-6) {
                continue;
            }
            float x0 = layout.plotX(a.roadStation(), range.totalStation());
            float x1 = layout.plotX(b.roadStation(), range.totalStation());
            if (x1 - x0 < 54f) {
                continue;
            }
            double grade = 100.0 * (b.elevation() - a.elevation()) / ds;
            if (!Double.isFinite(grade)) {
                continue;
            }
            boolean steep = maxGradePercent > 1e-6 && Math.abs(grade) > maxGradePercent + 1e-4;
            String label = Math.abs(grade) < 0.05
                ? "0.0%"
                : String.format("%+.1f%%", grade);
            ImVec2 size = ImGui.calcTextSize(label);
            float midX = (x0 + x1) * 0.5f;
            float y0 = layout.plotY(a.elevation(), range.minElevation(), range.maxElevation());
            float y1 = layout.plotY(b.elevation(), range.minElevation(), range.maxElevation());
            float midY = (y0 + y1) * 0.5f - size.y - 6f;
            midY = Math.max(layout.plotTop() + 4f, Math.min(layout.plotBottom() - size.y - 10f, midY));
            float textX = Math.max(layout.plotLeft() + 4f, Math.min(layout.plotRight() - size.x - 4f, midX - size.x * 0.5f));
            drawList.addRectFilled(
                textX - 3f, midY - 1f, textX + size.x + 3f, midY + size.y + 1f,
                COLOR_GRADE_PILL_BG, 2f);
            drawList.addText(textX, midY, steep ? COLOR_CONTROL_INVALID : COLOR_GRADE_LABEL, label);
        }
    }

    private static void drawHoverCrosshairAndReadout(
            ImDrawList drawList,
            ProfileChartLayout layout,
            RoadProfilePlotRange range,
            RoadProfileChartData chart,
            VerticalAlignmentProfileOverlay design,
            FlatElevationProfileOverlay flatOverlay,
            double stationDisplayScale) {
        float mouseX = ImGui.getMousePosX();
        float mouseY = ImGui.getMousePosY();
        if (mouseX < layout.plotLeft() || mouseX > layout.plotRight()
                || mouseY < layout.plotTop() || mouseY > layout.plotBottom()) {
            return;
        }
        drawList.addLine(mouseX, layout.plotTop(), mouseX, layout.plotBottom(), COLOR_CROSSHAIR, 1f);
        double station = layout.stationAtMouseX(mouseX, range.totalStation());
        double groundY = interpolateSeries(chart.stations(), chart.groundElevations(), station);
        double designY = Double.NaN;
        if (design != null && !design.isEmpty()) {
            designY = interpolateSeries(design.stations(), design.elevations(), station);
        } else if (flatOverlay != null && flatOverlay.showCurrent()) {
            designY = flatOverlay.currentElevation();
        }
        StringBuilder sb = new StringBuilder();
        sb.append(RoadStationing.format(station * stationDisplayScale, RoadStationFormat.DISTANCE_METERS));
        if (Double.isFinite(groundY)) {
            sb.append("  ").append(String.format("地形 %.1f", groundY));
        }
        if (Double.isFinite(designY)) {
            sb.append("  ").append(String.format("设计 %.1f", designY));
        }
        if (Double.isFinite(groundY) && Double.isFinite(designY)) {
            double delta = designY - groundY;
            if (Math.abs(delta) < 0.05) {
                sb.append("  平 0.0");
            } else if (delta > 0.0) {
                sb.append(String.format("  填 +%.1f", delta));
            } else {
                sb.append(String.format("  挖 %.1f", delta));
            }
        }
        String text = sb.toString();
        ImVec2 textSize = ImGui.calcTextSize(text);
        float padX = 6f;
        float padY = 3f;
        float boxW = textSize.x + padX * 2f;
        float boxH = textSize.y + padY * 2f;
        boolean placeLeft = mouseX > (layout.plotLeft() + layout.plotRight()) * 0.5f;
        float boxX = placeLeft ? layout.plotLeft() + 6f : layout.plotRight() - boxW - 6f;
        float boxY = layout.plotTop() + 5f;
        drawList.addRectFilled(boxX, boxY, boxX + boxW, boxY + boxH, COLOR_READOUT_BG, 3f);
        drawList.addRect(boxX, boxY, boxX + boxW, boxY + boxH, 0x55AAAAAA, 3f);
        drawList.addText(boxX + padX, boxY + padY, 0xFFE8EEF5, text);
    }

    static double interpolateSeries(List<Double> stations, List<Double> values, double station) {
        if (stations == null || values == null || stations.isEmpty() || stations.size() != values.size()) {
            return Double.NaN;
        }
        int n = stations.size();
        if (station <= stations.getFirst()) {
            Double v = values.getFirst();
            return v != null ? v : Double.NaN;
        }
        if (station >= stations.getLast()) {
            Double v = values.getLast();
            return v != null ? v : Double.NaN;
        }
        int lo = 0;
        int hi = n - 1;
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (stations.get(mid) <= station) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        Double v0 = values.get(lo);
        Double v1 = values.get(hi);
        if (v0 == null || v1 == null || !Double.isFinite(v0) || !Double.isFinite(v1)) {
            return Double.NaN;
        }
        double span = stations.get(hi) - stations.get(lo);
        if (span <= 1e-9) {
            return v0;
        }
        double t = (station - stations.get(lo)) / span;
        return v0 + (v1 - v0) * t;
    }

    private static ProfileControlPoint findHoveredControl(
            List<ProfileControlPoint> controls,
            ProfileChartLayout layout,
            RoadProfilePlotRange range,
            float mouseX,
            float mouseY) {
        if (controls == null || controls.isEmpty()) {
            return null;
        }
        double best = 12.0 * 12.0;
        ProfileControlPoint bestPoint = null;
        for (ProfileControlPoint point : controls) {
            float x = layout.plotX(point.roadStation(), range.totalStation());
            float y = layout.plotY(point.elevation(), range.minElevation(), range.maxElevation());
            double dist = (mouseX - x) * (mouseX - x) + (mouseY - y) * (mouseY - y);
            if (dist <= best) {
                best = dist;
                bestPoint = point;
            }
        }
        return bestPoint;
    }
}
