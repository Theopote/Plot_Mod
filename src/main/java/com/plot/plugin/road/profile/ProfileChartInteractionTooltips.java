package com.plot.plugin.road.profile;

import com.plot.plugin.road.ui.RoadUiFormat;
import com.plot.plugin.road.vertical.VerticalProfileControlPoints;
import com.plot.plugin.ui.PluginUiColors;
import com.plot.ui.component.UIUtils;
import com.plot.utils.PlotI18n;
import imgui.ImGui;

/** Hover tooltips for profile chart control points. */
final class ProfileChartInteractionTooltips {

    private ProfileChartInteractionTooltips() {
    }

    static void renderPviHover(
            ProfileControlPoint point,
            double maxGradePercent,
            double stationDisplayScale) {
        if (point == null) {
            return;
        }
        double scale = RoadProfileChartRenderer.sanitizeStationDisplayScale(stationDisplayScale);
        ImGui.beginTooltip();
        UIUtils.pushTooltipTextWrap();
        try {
            ImGui.textUnformatted(resolveHoverTitle(point));
            // 翻译串用 %s：先格式化为两位小数，避免 MC 对 %.nf 处理不一致打出全精度。
            ImGui.textUnformatted(PlotI18n.tr(
                "plugin.road.profile_pvi_hover_station",
                RoadUiFormat.format(point.roadStation() * scale)));
            ImGui.textUnformatted(PlotI18n.tr(
                "plugin.road.profile_pvi_hover_elevation",
                RoadUiFormat.format(point.elevation())));
            String left = point.leftGradePercent() != null
                ? RoadUiFormat.formatFixed(point.leftGradePercent(), 1) + "%" : "—";
            String right = point.rightGradePercent() != null
                ? RoadUiFormat.formatFixed(point.rightGradePercent(), 1) + "%" : "—";
            ImGui.textUnformatted(PlotI18n.tr("plugin.road.profile_pvi_hover_grades", left, right));
            if (VerticalProfileControlPoints.exceedsGradeLimit(point, maxGradePercent)) {
                com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
                    PluginUiColors.ERROR, PlotI18n.tr("plugin.road.profile_pvi_grade_exceeds_hint"));
            }
            ImGui.separator();
            if (point.endpoint()) {
                renderEndpointHints(point);
            } else if (point.role() == ProfilePointRole.JUNCTION_FIXED || point.sharedJunction()) {
                com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
                    PluginUiColors.HINT_GRAY,
                    PlotI18n.tr("plugin.road.profile_pvi_junction_fixed_hint"));
            } else if (point.role() == ProfilePointRole.USER_LOCKED) {
                com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
                    PluginUiColors.HINT_GRAY,
                    PlotI18n.tr("plugin.road.profile_pvi_user_locked_hint"));
            } else if (!point.elevationEditable()) {
                com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
                    PluginUiColors.HINT_GRAY,
                    PlotI18n.tr("plugin.road.profile_pvi_not_editable_hint"));
            } else {
                com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.road.profile_pvi_hover_drag_y"));
                com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.road.profile_pvi_hover_drag_shift"));
                com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(PluginUiColors.HINT_GRAY, PlotI18n.tr("plugin.road.profile_pvi_hover_right_click"));
            }
        } finally {
            UIUtils.popTooltipTextWrap();
            ImGui.endTooltip();
        }
    }

    private static String resolveHoverTitle(ProfileControlPoint point) {
        if (point.role() == ProfilePointRole.START_ENDPOINT
                || point.role() == ProfilePointRole.LOOP_SEAM_START) {
            return PlotI18n.tr("plugin.road.profile_pvi_hover_title_start");
        }
        if (point.role() == ProfilePointRole.END_ENDPOINT
                || point.role() == ProfilePointRole.LOOP_SEAM_END) {
            return PlotI18n.tr("plugin.road.profile_pvi_hover_title_end");
        }
        return PlotI18n.tr("plugin.road.profile_pvi_hover_title", point.pviIndex() + 1);
    }

    private static void renderEndpointHints(ProfileControlPoint point) {
        com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
            PluginUiColors.HINT_GRAY,
            PlotI18n.tr("plugin.road.profile_pvi_endpoint_hint"));
        if (point.elevationEditable()) {
            com.plot.plugin.road.ui.RoadUiWidgets.textColoredInline(
                PluginUiColors.HINT_GRAY,
                PlotI18n.tr("plugin.road.profile_pvi_hover_drag_y"));
        }
    }
}
