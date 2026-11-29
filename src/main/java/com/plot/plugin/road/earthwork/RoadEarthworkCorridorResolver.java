package com.plot.plugin.road.earthwork;

import com.plot.api.geometry.Vec2d;
import com.plot.core.geometry.RegionGeometry;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.alignment.PlanCenterlineSample;
import com.plot.plugin.road.geometry.RoadCorridorGeometry;
import com.plot.plugin.road.geometry.RoadCorridorGeometryBuilder;
import com.plot.plugin.road.geometry.RoadCorridorWidth;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.section.CrossSectionStationEvents;
import com.plot.plugin.road.model.section.ResolvedCrossSection;
import com.plot.plugin.road.model.section.VariableCrossSectionResolver;
import com.plot.plugin.road.station.RoadStationing;
import com.plot.plugin.road.station.OrientedRoadSegment;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.TreeSet;

import java.util.List;
import java.util.Objects;

/**
 * 从道路几何解析土方走廊轮廓与中心线。
 */
public final class RoadEarthworkCorridorResolver {

    private RoadEarthworkCorridorResolver() {
    }

    /**
     * Full corridor region (outer + holes). Empty when geometry is invalid or self-intersecting.
     */
    public static RegionGeometry resolveRegion(
            RoadNetwork network,
            RoadEdge edge,
            RoadSystemConfig config,
            int extraMarginBlocks) {
        if (network == null || edge == null || config == null) {
            return RegionGeometry.empty();
        }
        var road = network.getRoadForEdge(edge);
        if (VariableCrossSectionResolver.hasVariableSections(road)) {
            return resolveVariableRegion(network, edge, config, extraMarginBlocks);
        }
        List<Vec2d> centerline = RoadPlanGeometry.resolveEdgeCenterline(network, edge);
        if (centerline.size() < 2) {
            return RegionGeometry.empty();
        }
        double halfWidth = resolveCorridorHalfWidth(network, edge, config, extraMarginBlocks);
        if (halfWidth <= 0.0) {
            return RegionGeometry.empty();
        }
        boolean closed = isEdgeCorridorClosed(network, edge);
        RoadCorridorGeometry geometry = buildCorridorGeometry(centerline, halfWidth, closed);
        return RoadCorridorGeometryBuilder.toRegionGeometry(geometry);
    }

    private static RegionGeometry resolveVariableRegion(
            RoadNetwork network, RoadEdge edge, RoadSystemConfig config, int extraMarginBlocks) {
        var road = network.getRoadForEdge(edge);
        List<OrientedRoadSegment> orientations = RoadStationing.orientedSegmentsForEdge(network, road, edge.getId());
        List<List<PlanCenterlineSample>> slices = RoadPlanGeometry.resolveEdgeTraversalSliceSamples(network, edge, 1.0);
        if (slices.isEmpty() || slices.size() != orientations.size()) {
            return RegionGeometry.empty();
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < slices.size(); i++) {
            order.add(i);
        }
        order.sort(Comparator.comparingDouble(i -> orientations.get(i).geometryChainStart()));
        var variable = road.getVariableCrossSections();
        var definitions = variable.sortedStations();
        if (definitions.isEmpty()) {
            return RegionGeometry.empty();
        }
        var profile = new VariableCrossSectionResolver.Profile(road.getCrossSection(),
            definitions, variable.getTransitionMode(), config);
        List<Vec2d> points = new ArrayList<>();
        List<Double> widths = new ArrayList<>();
        for (int index : order) {
            OrientedRoadSegment slice = orientations.get(index);
            double start = RoadStationing.toCanonicalChainage(network, road, slice.startStation());
            double end = RoadStationing.toCanonicalChainage(network, road, slice.endStation());
            if (!Double.isFinite(start) || !Double.isFinite(end) || end <= start || slices.get(index).size() < 2) {
                return RegionGeometry.empty();
            }
            TreeSet<Double> stations = new TreeSet<>(CrossSectionStationEvents.between(variable, start, end, true));
            for (PlanCenterlineSample sample : slices.get(index)) {
                if (sample.canonicalStation() >= start && sample.canonicalStation() <= end) {
                    stations.add(sample.canonicalStation());
                }
            }
            // An interior LOOP seam has two sections at one position. Keep the exact
            // 0-side and sample the L-side just inside its own slice.
            if (orientations.size() > 1 && end == RoadPlanGeometry.canonicalLength(network, road)) {
                stations.remove(end);
                stations.add(end - Math.min(0.01, (end - start) * 0.5));
            }
            for (double station : slice.forward() ? stations : stations.descendingSet()) {
                var point = RoadPlanGeometry.pointAtStation(network, road, station);
                if (point.isEmpty()) {
                    return RegionGeometry.empty();
                }
                var section = profile.resolve(station);
                points.add(point.get());
                widths.add(RoadCorridorWidth.pavementHalfWidthBlocks(section) + Math.max(0, extraMarginBlocks));
            }
        }
        return RoadCorridorGeometryBuilder.toRegionGeometry(
            RoadCorridorGeometryBuilder.build(points, widths, isEdgeCorridorClosed(network, edge)));
    }

    public static List<Vec2d> resolveCenterline(RoadNetwork network, RoadEdge edge) {
        if (network == null || edge == null) {
            return List.of();
        }
        return RoadPlanGeometry.resolveEdgeCenterline(network, edge);
    }

    public static double resolveCorridorHalfWidth(
            RoadNetwork network,
            RoadEdge edge,
            RoadSystemConfig config,
            int extraMarginBlocks) {
        ResolvedCrossSection crossSection = RoadModelUtils.resolveCrossSection(network, edge, config);
        double halfWidth = RoadCorridorWidth.pavementHalfWidthBlocks(crossSection);
        return halfWidth + Math.max(0, extraMarginBlocks);
    }

    public static RoadCorridorGeometry buildCorridorGeometry(
            List<Vec2d> centerline,
            double halfWidth,
            boolean closed) {
        return RoadCorridorGeometryBuilder.build(centerline, halfWidth, closed);
    }

    public static List<Vec2d> buildCorridorPolygon(List<Vec2d> centerline, double halfWidth) {
        return buildCorridorPolygon(centerline, halfWidth, RoadCorridorGeometryBuilder.isGeometricallyClosed(centerline));
    }

    public static List<Vec2d> buildCorridorPolygon(List<Vec2d> centerline, double halfWidth, boolean closed) {
        RoadCorridorGeometry geometry = buildCorridorGeometry(centerline, halfWidth, closed);
        return geometry.primaryFillContour();
    }

    /**
     * Edge closure follows the same node identity used by the road topology.
     */
    static boolean isEdgeCorridorClosed(RoadNetwork network, RoadEdge edge) {
        return network != null && edge != null && edge.getStartNodeId() != null
            && Objects.equals(edge.getStartNodeId(), edge.getEndNodeId());
    }
}
