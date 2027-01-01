package com.plot.plugin.road.profile;

import com.plot.plugin.road.vertical.FlatElevationProfileOverlay;
import com.plot.plugin.road.vertical.RoadVerticalMode;
import com.plot.plugin.road.vertical.VerticalAlignmentProfileOverlay;
import com.plot.utils.PlotI18n;
import imgui.ImGui;

import java.util.List;

/** 纵断面图分层图例（raw / trend / road / design）。 */
public final class ProfileChartLegend {

    private static final int COLOR_INTERSECTION_AT_GRADE = 0xFF66CCFF;
    private static final int COLOR_INTERSECTION_OTHER = 0xFFCC99FF;

    private ProfileChartLegend() {
    }

    public static void renderCompact(
            ProfileChartRenderMode chartMode,
            RoadVerticalMode verticalMode,
            boolean flatMode,
            boolean buildPreviewStale,
            RoadProfileChartData chart) {
        renderCompact(
            chartMode,
            verticalMode,
            flatMode,
            buildPreviewStale,
            chartMode.showBuildProfileLine(),
            chart);
    }

    public static void renderCompact(
            ProfileChartRenderMode chartMode,
            RoadVerticalMode verticalMode,
            boolean flatMode,
            boolean buildPreviewStale,
            boolean showBuildProfile,
            RoadProfileChartData chart) {
        renderCompact(
            chartMode,
            verticalMode,
            flatMode,
            buildPreviewStale,
            showBuildProfile,
            chart,
            List.of());
    }

    /**
     * 编辑器 / 概览紧凑图例（单行）。
     * 编辑器顺序：地形 → 设计 →（可选）建造 → 当前道路/立交/平交 → 水面。
     */
    public static void renderCompact(
            ProfileChartRenderMode chartMode,
            RoadVerticalMode verticalMode,
            boolean flatMode,
            boolean buildPreviewStale,
            boolean showBuildProfile,
            RoadProfileChartData chart,
            List<RoadProfileIntersection> intersections) {
        boolean showWaterSurface = chart != null && chart.hasWaterElevations();
        if (flatMode) {
            renderFlatCompactLegend(showWaterSurface, intersections);
            return;
        }
        if (chartMode == ProfileChartRenderMode.EDITOR) {
            renderCompactEditorLegend(showWaterSurface, intersections);
            return;
        }
        // 单卡/旧入口：不知是否叠了设计线时不列设计项，避免 AUTO 道路空挂图例。
        renderCompactOverviewLegend(showWaterSurface, false);
    }

    /**
     * @param flatBaseY 全网统一标高 / 水平基准线时的 Y；非 null 时图例列出青色水平设计线。
     */
    public static void renderCompactOverview(
            RoadProfileChartData chart,
            boolean showDesignProfile,
            Integer flatBaseY) {
        boolean showWaterSurface = chart != null && chart.hasWaterElevations();
        renderCompactOverviewLegend(showWaterSurface, showDesignProfile, flatBaseY);
    }

    private static void renderCompactOverviewLegend(
            boolean showWaterSurface,
            boolean showDesignProfile) {
        renderCompactOverviewLegend(showWaterSurface, showDesignProfile, null);
    }

    private static final int FLAT_BASE_COLOR = 0xFF66D9EF;
    private static final int FLAT_SUGGESTED_COLOR = 0xFFFFB84D;

    private static void renderCompactOverviewLegend(
            boolean showWaterSurface,
            boolean showDesignProfile,
            Integer flatBaseY) {
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.RAW_TERRAIN,
            "\u25A0 " + PlotI18n.tr("plugin.road.profile_ground"));
        if (showDesignProfile) {
            ImGui.sameLine();
            // 与缩略图 VA 绿线对齐；建造台阶常见不可见，不列「方块铺设」。
            com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
                ProfileChartSeriesStyle.DESIGN_PROFILE,
                "\u25A0 " + PlotI18n.tr("plugin.road.profile_design_elevation"));
        }
        if (flatBaseY != null) {
            ImGui.sameLine();
            com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(FLAT_BASE_COLOR, "--- " + PlotI18n.tr(
                "plugin.road.profile_flat_base_y",
                flatBaseY));
        }
        appendWaterSurfaceLegend(showWaterSurface);
    }

    private static void renderCompactEditorLegend(
            boolean showWaterSurface,
            List<RoadProfileIntersection> intersections) {
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.RAW_TERRAIN,
            "\u25A0 " + PlotI18n.tr("plugin.road.profile_ground"));
        ImGui.sameLine();
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.DESIGN_PROFILE,
            "\u25A0 " + PlotI18n.tr("plugin.road.profile_design_elevation"));
        // 建造预览线仍绘制；过期态由页脚芯片说明，图例不再列「上次预览（已过期）」。
        // 方向说明：剖面图已标「起点/终点」，图例不再重复。
        appendIntersectionLegendInline(intersections);
        appendWaterSurfaceLegend(showWaterSurface);
    }

    private static void renderFlatCompactLegend(
            boolean showWaterSurface,
            List<RoadProfileIntersection> intersections) {
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.RAW_TERRAIN,
            "\u25A0 " + PlotI18n.tr("plugin.road.profile_ground"));
        // 同上：建造预览线不进紧凑图例，避免与设计线语义打架。
        appendIntersectionLegendInline(intersections);
        appendWaterSurfaceLegend(showWaterSurface);
    }

    private static void appendWaterSurfaceLegend(boolean showWaterSurface) {
        if (!showWaterSurface) {
            return;
        }
        ImGui.sameLine();
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.WATER_SURFACE,
            "--- " + PlotI18n.tr("plugin.road.profile_water_surface"));
    }

    /**
     * 将路口图示接在当前行末尾（sameLine），避免另起一行。
     * 立交只标 ◇ 相交道路；平交标 ●。本路立交 ○ 语义易与「整条当前道路」混淆，不进图例。
     */
    private static void appendIntersectionLegendInline(List<RoadProfileIntersection> intersections) {
        if (intersections == null || intersections.isEmpty()) {
            return;
        }
        boolean hasGradeSeparated = false;
        boolean hasAtGrade = false;
        for (RoadProfileIntersection intersection : intersections) {
            if (intersection.gradeSeparated()) {
                hasGradeSeparated = true;
            } else {
                hasAtGrade = true;
            }
        }
        if (hasGradeSeparated) {
            ImGui.sameLine();
            com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
                COLOR_INTERSECTION_OTHER,
                "\u25C7 " + PlotI18n.tr("plugin.road.profile_intersection_marker_grade"));
        }
        if (hasAtGrade) {
            ImGui.sameLine();
            com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
                COLOR_INTERSECTION_AT_GRADE,
                "\u25CF " + PlotI18n.tr("plugin.road.profile_intersection_marker"));
        }
    }

    public static void renderSeriesLegend(
            RoadVerticalMode verticalMode,
            boolean flatMode,
            VerticalAlignmentProfileOverlay design,
            FlatElevationProfileOverlay flatOverlay,
            boolean buildPreviewStale) {
        if (flatMode) {
            renderFlatLegend(flatOverlay, buildPreviewStale);
            return;
        }
        ProfileChartGuideSemantics guideSemantics = ProfileChartGuideSemantics.fromVerticalMode(verticalMode);
        if (guideSemantics == ProfileChartGuideSemantics.TERRAIN_TREND) {
            renderTerrainAdaptiveLegend(buildPreviewStale);
            return;
        }
        renderGeneralLegend(verticalMode, design, buildPreviewStale, guideSemantics);
    }

    private static void renderTerrainAdaptiveLegend(boolean buildPreviewStale) {
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.RAW_TERRAIN,
            "\u25A0 " + PlotI18n.tr("plugin.road.profile_terrain_raw"));
        ImGui.sameLine();
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.WATER_SURFACE,
            "--- " + PlotI18n.tr("plugin.road.profile_water_surface"));
        ImGui.sameLine();
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.TERRAIN_TREND,
            "--- " + PlotI18n.tr("plugin.road.profile_terrain_trend"));
        ImGui.sameLine();
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.DESIGN_PROFILE,
            "\u25A0 " + PlotI18n.tr("plugin.road.profile_design_elevation"));
        ImGui.sameLine();
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.BUILD_PROFILE,
            "\u25A0 " + buildProfileLabel(buildPreviewStale));
    }

    private static void renderGeneralLegend(
            RoadVerticalMode verticalMode,
            VerticalAlignmentProfileOverlay design,
            boolean buildPreviewStale,
            ProfileChartGuideSemantics guideSemantics) {
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.RAW_TERRAIN,
            "\u25A0 " + PlotI18n.tr("plugin.road.profile_ground"));
        ImGui.sameLine();
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.DESIGN_PROFILE,
            "\u25A0 " + PlotI18n.tr("plugin.road.profile_design_elevation"));
        ImGui.sameLine();
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.BUILD_PROFILE,
            "\u25A0 " + buildProfileLabel(buildPreviewStale));
        if (guideSemantics == ProfileChartGuideSemantics.GUIDE_LINE) {
            ImGui.sameLine();
            com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
                ProfileChartSeriesStyle.GUIDE_LINE,
                "--- " + PlotI18n.tr("plugin.road.profile_guide"));
        }
    }

    private static void renderFlatLegend(
            FlatElevationProfileOverlay flatOverlay,
            boolean buildPreviewStale) {
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.RAW_TERRAIN,
            "\u25A0 " + PlotI18n.tr("plugin.road.profile_ground"));
        ImGui.sameLine();
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            ProfileChartSeriesStyle.BUILD_PROFILE,
            "\u25A0 " + buildProfileLabel(buildPreviewStale));
        if (flatOverlay != null && flatOverlay.showCurrent()) {
            ImGui.sameLine();
            com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(FLAT_BASE_COLOR, "--- " + PlotI18n.tr(
                "plugin.road.profile_flat_base_y",
                flatOverlay.currentElevation()));
        }
        if (flatOverlay != null && flatOverlay.showSuggested()) {
            ImGui.sameLine();
            com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(FLAT_SUGGESTED_COLOR, "=== " + PlotI18n.tr(
                "plugin.road.profile_flat_suggested",
                flatOverlay.suggestedElevation()));
        }
    }

    private static String buildProfileLabel(boolean buildPreviewStale) {
        return buildPreviewStale
            ? PlotI18n.tr("plugin.road.profile_last_preview_stale")
            : PlotI18n.tr("plugin.road.profile_build_elevation");
    }

}
