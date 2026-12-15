package com.plot.plugin.road.vertical;

import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.pipeline.profile.VerticalAlignmentProfileSupport;
import com.plot.plugin.road.station.RoadStationing;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;

/**
 * 设计纵断面叠加线：道路级 canonical station + double 高程。
 */
public record VerticalAlignmentProfileOverlay(List<Double> stations, List<Double> elevations) {

    private static final double MIN_SAMPLE_SPACING = 2.0;

    public VerticalAlignmentProfileOverlay(List<Double> stations, List<Double> elevations) {
        this.stations = List.copyOf(stations);
        this.elevations = List.copyOf(elevations);
    }

    public boolean isEmpty() {
        return stations.size() < 2;
    }

    public static Optional<VerticalAlignmentProfileOverlay> forRoad(RoadNetwork network, Road road) {
        if (network == null || road == null) {
            return Optional.empty();
        }
        if (!RoadStationing.isStationable(network, road)) {
            return Optional.empty();
        }
        if (!VerticalAlignmentProfileSupport.shouldUseVerticalAlignment(network, road)) {
            return Optional.empty();
        }
        double maxGrade = road.getMaxSlope() != null ? road.getMaxSlope() : 8.0;
        RoadVerticalAlignment alignment = RoadVerticalAlignmentResolver.resolveSynced(
                network, road, maxGrade);
        return forAlignment(network, road, alignment);
    }

    /**
     * 从指定 alignment 采样设计纵断面叠加线（Draft 预览）。
     * <p>
     * 不要求道路当前为 {@code MANUAL_PROFILE}：编辑草稿可能仍挂在
     * {@code FIT_TERRAIN} 上，只要 alignment 可求值即可显示绿线。
     */
    public static Optional<VerticalAlignmentProfileOverlay> forAlignment(
            RoadNetwork network,
            Road road,
            RoadVerticalAlignment alignment) {
        if (network == null || road == null || alignment == null) {
            return Optional.empty();
        }
        if (!RoadStationing.isStationable(network, road)) {
            return Optional.empty();
        }
        if (!VerticalAlignmentGeometry.isEvaluable(alignment)) {
            return Optional.empty();
        }
        double roadLength = RoadStationing.canonicalLength(network, road);
        if (!Double.isFinite(roadLength) || roadLength <= 0
                || alignment.endStation() < 0 || alignment.startStation() > roadLength) {
            return Optional.empty();
        }
        // Bound uniform sampling by visible road length, even for an oversized draft.
        double spacing = Math.max(MIN_SAMPLE_SPACING, roadLength / 80.0);
        var stations = new TreeSet<Double>();
        stations.add(0.0);
        stations.add(roadLength);
        for (int i = 1; i < 80 && i * spacing < roadLength; i++) {
            stations.add(i * spacing);
        }
        var points = alignment.getPvis();
        for (var point : points) stations.add(point.getStation());
        for (var curve : VerticalAlignmentValidator.curveIntervals(points)) {
            stations.add(curve.bvcStation());
            stations.add(curve.evcStation());
        }
        List<Double> sampleStations = new ArrayList<>();
        List<Double> sampleElevations = new ArrayList<>();
        for (double station : stations.subSet(0.0, true, roadLength, true)) {
            // Extend each end from its nearest authored point, never from the opposite end.
            double sample = Math.clamp(station, alignment.startStation(), alignment.endStation());
            var elevation = VerticalAlignmentGeometry.elevationAt(alignment, sample);
            if (elevation.isEmpty()) return Optional.empty();
            sampleStations.add(station);
            sampleElevations.add(elevation.getAsDouble());
        }
        return Optional.of(new VerticalAlignmentProfileOverlay(sampleStations, sampleElevations));
    }
}
