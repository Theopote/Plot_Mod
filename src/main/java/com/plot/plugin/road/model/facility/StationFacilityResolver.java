package com.plot.plugin.road.model.facility;

import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.station.ChainageDisplayContext;
import com.plot.plugin.road.station.RoadStationFormat;
import com.plot.plugin.road.station.RoadStationing;
import com.plot.utils.PlotI18n;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * 沿桩号解析有效附属设施区间。
 */
public final class StationFacilityResolver {

    private static final double EPSILON = 1e-9;

    private StationFacilityResolver() {
    }

    public static boolean hasStationFacilities(Road road) {
        return road != null
            && road.getStationFacilities() != null
            && !road.getStationFacilities().isEmpty();
    }

    public static boolean isActive(StationFacilityRun run, double chainage, double roadEnd) {
        if (run == null || !Double.isFinite(chainage)) {
            return false;
        }
        if (chainage + EPSILON < run.getStartStation()) {
            return false;
        }
        double end = run.getEndStation() != null ? run.getEndStation() : roadEnd;
        return chainage <= end + EPSILON;
    }

    public static List<StationFacilityRun> activeAt(Road road, double chainage, double roadEnd) {
        if (road == null || road.getStationFacilities() == null || road.getStationFacilities().isEmpty()) {
            return List.of();
        }
        List<StationFacilityRun> active = new ArrayList<>();
        for (StationFacilityRun run : road.getStationFacilities().sortedRuns()) {
            if (isActive(run, chainage, roadEnd)) {
                active.add(run);
            }
        }
        return List.copyOf(active);
    }

    public static List<StationFacilityRun> activeAt(RoadNetwork network, Road road, double chainage) {
        if (network == null || road == null) {
            return List.of();
        }
        return activeAt(road, chainage, RoadStationing.canonicalLength(network, road));
    }

    public static List<StationFacilityRun> activeInRange(
            Road road,
            double rangeStart,
            double rangeEnd,
            double roadEnd) {
        if (road == null || road.getStationFacilities() == null || road.getStationFacilities().isEmpty()) {
            return List.of();
        }
        if (!Double.isFinite(rangeStart) || !Double.isFinite(rangeEnd) || rangeEnd + EPSILON < rangeStart) {
            return List.of();
        }
        List<StationFacilityRun> active = new ArrayList<>();
        for (StationFacilityRun run : road.getStationFacilities().sortedRuns()) {
            double runEnd = run.getEndStation() != null ? run.getEndStation() : roadEnd;
            if (runEnd + EPSILON < rangeStart || run.getStartStation() - EPSILON > rangeEnd) {
                continue;
            }
            active.add(run);
        }
        return List.copyOf(active);
    }

    public static List<StationFacilityRun> activeOnEdge(RoadNetwork network, Road road, RoadEdge edge) {
        if (network == null || road == null || edge == null) {
            return List.of();
        }
        if (!RoadStationing.isStationable(network, road)) {
            return List.of();
        }
        double roadEnd = RoadStationing.canonicalLength(network, road);
        java.util.LinkedHashSet<StationFacilityRun> matched = new java.util.LinkedHashSet<>();
        for (var oriented : RoadStationing.orientedSegments(network, road)) {
            if (!edge.getId().equals(oriented.edgeId())) {
                continue;
            }
            matched.addAll(activeInRange(road, oriented.startStation(), oriented.endStation(), roadEnd));
        }
        return List.copyOf(matched);
    }

    public static boolean hasActiveKind(
            RoadNetwork network,
            Road road,
            double chainage,
            RoadFacilityKind kind) {
        if (kind == null) {
            return false;
        }
        for (StationFacilityRun run : activeAt(network, road, chainage)) {
            if (run.getKind() == kind) {
                return true;
            }
        }
        return false;
    }

    public static EnumSet<RoadFacilityKind> activeKindsAt(RoadNetwork network, Road road, double chainage) {
        EnumSet<RoadFacilityKind> kinds = EnumSet.noneOf(RoadFacilityKind.class);
        for (StationFacilityRun run : activeAt(network, road, chainage)) {
            kinds.add(run.getKind());
        }
        return kinds;
    }

    public static String describe(StationFacilityRun run, RoadStationFormat format) {
        if (run == null) {
            return "";
        }
        String start = RoadStationing.format(run.getStartStation(), format);
        String end = run.getEndStation() != null
            ? RoadStationing.format(run.getEndStation(), format)
            : "END";
        return describeRun(run, start, end);
    }

    public static String describe(StationFacilityRun run, ChainageDisplayContext display) {
        if (run == null || display == null) {
            return "";
        }
        String start = display.format(run.getStartStation());
        String end = run.getEndStation() != null
            ? display.format(run.getEndStation())
            : display.format(display.totalLength());
        return describeRun(run, start, end);
    }

    private static String describeRun(StationFacilityRun run, String start, String end) {
        return describeLabels(
            start,
            end,
            run.getKind(),
            run.getSide(),
            run.getHeight(),
            run.getMaterial());
    }

    /** 本地化 kind/side 的区间摘要（供 UI 与 {@link #describe} 共用）。 */
    public static String describeLabels(
            String start,
            String end,
            RoadFacilityKind kind,
            RoadFacilitySide side,
            Double height,
            String material) {
        StringBuilder line = new StringBuilder()
            .append(start)
            .append('-')
            .append(end)
            .append(' ')
            .append(kindLabel(kind))
            .append(' ')
            .append(sideLabel(side));
        if (height != null) {
            line.append(' ').append(PlotI18n.tr(
                "plugin.road.station_facility_summary_height", formatHeight(height)));
        }
        if (material != null && !material.isBlank()) {
            line.append(' ').append(PlotI18n.tr(
                "plugin.road.station_facility_summary_material",
                com.plot.plugin.road.RoadMaterialUtils.getDisplayName(material.trim())));
        }
        return line.toString();
    }

    private static String kindLabel(RoadFacilityKind kind) {
        if (kind == RoadFacilityKind.RETAINING_WALL) {
            return PlotI18n.tr("plugin.road.station_facility_kind.retaining_wall");
        }
        if (kind == RoadFacilityKind.GUARDRAIL) {
            return PlotI18n.tr("plugin.road.station_facility_kind.guardrail");
        }
        return kind != null ? kind.name() : "";
    }

    private static String sideLabel(RoadFacilitySide side) {
        if (side == null) {
            return "";
        }
        return switch (side) {
            case LEFT -> PlotI18n.tr("plugin.road.station_facility_side.left");
            case RIGHT -> PlotI18n.tr("plugin.road.station_facility_side.right");
            case BOTH -> PlotI18n.tr("plugin.road.station_facility_side.both");
        };
    }

    private static String formatHeight(double height) {
        if (Math.abs(height - Math.rint(height)) < EPSILON) {
            return String.valueOf((int) Math.rint(height));
        }
        return String.format("%.1f", height);
    }
}
