package com.plot.plugin.road.model.section;

import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.station.ChainageDisplayContext;
import com.plot.plugin.road.station.RoadStationFormat;
import com.plot.plugin.road.station.RoadStationing;

import java.util.Comparator;
import java.util.List;

/**
 * 沿桩号解析有效横断面。
 * <p>
 * {@link VariableCrossSectionTransitionMode#STEP}：阶梯函数（取不大于查询桩号的最大断面桩号）。
 * {@link VariableCrossSectionTransitionMode#SMOOTH}：相邻桩号间对宽度等连续量线性插值。
 */
public final class VariableCrossSectionResolver {

    private static final double EPSILON = 1e-9;

    private VariableCrossSectionResolver() {
    }

    public static boolean hasVariableSections(Road road) {
        return road != null
            && road.getVariableCrossSections() != null
            && !road.getVariableCrossSections().isEmpty();
    }

    /**
     * 返回当前生效的断面模板（阶梯语义：不大于 chainage 的最近桩号；之前用道路默认）。
     * 平滑模式下生成/预览请用 {@link #resolve}，本方法仍返回键控模板以便编辑与描述。
     */
    public static RoadCrossSection resolveTemplate(Road road, double chainage) {
        if (road == null) {
            return new RoadCrossSection();
        }
        RoadCrossSection base = road.getCrossSection();
        RoadVariableCrossSections variable = road.getVariableCrossSections();
        if (variable == null || variable.isEmpty()) {
            return base != null ? base : new RoadCrossSection();
        }
        List<StationCrossSection> sorted = variable.sortedStations();
        if (sorted.isEmpty()) {
            return base != null ? base : new RoadCrossSection();
        }

        StationCrossSection active = null;
        for (StationCrossSection entry : sorted) {
            if (entry.getStation() <= chainage + EPSILON) {
                active = entry;
            } else {
                break;
            }
        }
        if (active != null) {
            return active.getCrossSection();
        }
        return base != null ? base : new RoadCrossSection();
    }

    public static ResolvedCrossSection resolve(
            RoadNetwork network,
            Road road,
            double chainage,
            RoadSystemConfig defaults) {
        if (road == null) {
            return ResolvedCrossSection.fromConfig(defaults);
        }
        RoadCrossSection base = road.getCrossSection() != null ? road.getCrossSection() : new RoadCrossSection();
        RoadVariableCrossSections variable = road.getVariableCrossSections();
        if (variable == null || variable.isEmpty()) {
            return base.resolve(defaults);
        }
        // Illegal definitions must not silently fall back to the base section.
        if (!variable.isValid()) {
            return ResolvedCrossSection.fromConfig(defaults);
        }
        List<StationCrossSection> sorted = variable.sortedStations();
        if (sorted.isEmpty()) {
            return ResolvedCrossSection.fromConfig(defaults);
        }
        return resolve(
            base,
            sorted,
            variable.getTransitionMode(),
            chainage,
            defaults);
    }

    /**
     * 用显式桩号列表解析（设计器草稿预览，不必先写回 {@link Road}）。
     */
    public static ResolvedCrossSection resolve(
            RoadCrossSection baseSection,
            List<StationCrossSection> stations,
            VariableCrossSectionTransitionMode mode,
            double chainage,
            RoadSystemConfig defaults) {
        RoadCrossSection base = baseSection != null ? baseSection : new RoadCrossSection();
        if (stations == null || stations.isEmpty()) {
            return base.resolve(defaults);
        }
        if (!Double.isFinite(chainage)) {
            return base.resolve(defaults);
        }
        List<StationCrossSection> sorted = stations.stream()
            .filter(java.util.Objects::nonNull)
            .sorted(Comparator.comparingDouble(StationCrossSection::getStation))
            .toList();
        if (sorted.isEmpty()) {
            return base.resolve(defaults);
        }
        for (int i = 1; i < sorted.size(); i++) {
            if (sorted.get(i).getStation() <= sorted.get(i - 1).getStation() + EPSILON) {
                return ResolvedCrossSection.fromConfig(defaults);
            }
        }

        if (mode != VariableCrossSectionTransitionMode.SMOOTH) {
            StationCrossSection active = null;
            for (StationCrossSection entry : sorted) {
                if (entry.getStation() <= chainage + EPSILON) {
                    active = entry;
                } else {
                    break;
                }
            }
            return (active != null ? active.getCrossSection() : base).resolve(defaults);
        }

        StationCrossSection prev = null;
        StationCrossSection next = null;
        for (StationCrossSection entry : sorted) {
            if (entry.getStation() <= chainage + EPSILON) {
                prev = entry;
            } else {
                next = entry;
                break;
            }
        }
        // 首个桩号之前：隐式以 station=0 的道路默认断面为起点锚点，与 firstStation 插值。
        if (prev == null) {
            if (next != null && next.getStation() > EPSILON) {
                double t = Math.clamp(chainage / next.getStation(), 0.0, 1.0);
                return ResolvedCrossSection.lerpContinuous(
                    base.resolve(defaults),
                    next.getCrossSection().resolve(defaults),
                    t);
            }
            return base.resolve(defaults);
        }
        if (next == null) {
            return prev.getCrossSection().resolve(defaults);
        }
        double span = next.getStation() - prev.getStation();
        double t = span > EPSILON ? (chainage - prev.getStation()) / span : 0.0;
        if (t <= 0.0) {
            return prev.getCrossSection().resolve(defaults);
        }
        if (t >= 1.0) {
            return next.getCrossSection().resolve(defaults);
        }
        return ResolvedCrossSection.lerpContinuous(
            prev.getCrossSection().resolve(defaults),
            next.getCrossSection().resolve(defaults),
            t);
    }

    /** Resolved anchors shared by span stamping and neighbor projection. */
    public static final class Profile {
        private final double[] stations;
        private final ResolvedCrossSection[] sections;
        private final ResolvedCrossSection base;
        private final boolean smooth;
        private final int maxCarriagewayWidth;

        public Profile(RoadCrossSection base, List<StationCrossSection> sorted,
                       VariableCrossSectionTransitionMode mode, RoadSystemConfig defaults) {
            this.base = base.resolve(defaults);
            this.smooth = mode == VariableCrossSectionTransitionMode.SMOOTH;
            stations = new double[sorted.size()];
            sections = new ResolvedCrossSection[sorted.size()];
            int maximum = this.base.carriagewayWidth;
            for (int i = 0; i < sorted.size(); i++) {
                stations[i] = sorted.get(i).getStation();
                sections[i] = sorted.get(i).getCrossSection().resolve(defaults);
                maximum = Math.max(maximum, sections[i].carriagewayWidth);
            }
            maxCarriagewayWidth = maximum;
        }

        public ResolvedCrossSection resolve(double chainage) {
            if (!Double.isFinite(chainage)) {
                return base;
            }
            int next = firstAfter(chainage);
            ResolvedCrossSection from = next == 0 ? base : sections[next - 1];
            double t = blendFraction(chainage, next);
            return t > 0 ? ResolvedCrossSection.lerpContinuous(from, sections[next], t) : from;
        }

        public int carriagewayWidth(double chainage) {
            if (!Double.isFinite(chainage)) {
                return base.carriagewayWidth;
            }
            int next = firstAfter(chainage);
            ResolvedCrossSection from = next == 0 ? base : sections[next - 1];
            double t = blendFraction(chainage, next);
            return t > 0 ? ResolvedCrossSection.lerpContinuous(from, sections[next], t).carriagewayWidth
                : from.carriagewayWidth;
        }

        public int maxCarriagewayWidth() {
            return maxCarriagewayWidth;
        }

        private int firstAfter(double chainage) {
            int low = 0;
            int high = stations.length;
            while (low < high) {
                int middle = (low + high) >>> 1;
                if (stations[middle] <= chainage + EPSILON) {
                    low = middle + 1;
                } else {
                    high = middle;
                }
            }
            return low;
        }

        private double blendFraction(double chainage, int next) {
            if (!smooth || next >= stations.length || !Double.isFinite(chainage)) {
                return 0.0;
            }
            double start = next == 0 ? 0.0 : stations[next - 1];
            double span = stations[next] - start;
            return span > EPSILON ? Math.clamp((chainage - start) / span, 0, 1) : 0.0;
        }
    }

    public static ResolvedCrossSection resolveForEdge(
            RoadNetwork network,
            RoadEdge edge,
            RoadSystemConfig defaults) {
        if (network == null || edge == null) {
            return ResolvedCrossSection.fromConfig(defaults);
        }
        String roadId = edge.getRoadId();
        Road road = roadId != null ? network.getRoad(roadId) : null;
        if (road == null) {
            return ResolvedCrossSection.fromConfig(defaults);
        }
        if (RoadStationing.isStationable(network, road)) {
            double station = RoadStationing.segmentStartStation(network, road, edge.getId());
            if (station >= 0.0) {
                return resolve(network, road, station, defaults);
            }
        }
        return road.getCrossSection().resolve(defaults);
    }

    /** 沿路查询点摘要：桩号 + 该处生效的 W/L（阶梯或平滑插值后）。 */
    public static String describeResolved(
            double chainage,
            ResolvedCrossSection resolved,
            ChainageDisplayContext display) {
        String stationText = display != null
            ? display.format(chainage)
            : RoadStationing.format(chainage, RoadStationFormat.DISTANCE_METERS);
        if (resolved == null) {
            return stationText;
        }
        return stationText + " W=" + resolved.carriagewayWidth + " L=" + resolved.laneCount;
    }
}
