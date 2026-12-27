package com.plot.plugin.road.vertical;

import com.plot.plugin.road.model.ManualElevationOrigin;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.station.RoadStationing;
import com.plot.plugin.road.station.OrientedRoadSegment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Synchronizes manual profile PVIs with shared at-grade junction elevations. */
public final class VerticalAlignmentJunctionSynchronizer {
    private static final double STATION_TOLERANCE = 0.26;
    private VerticalAlignmentJunctionSynchronizer() { }

    public static int synchronize(RoadNetwork network, Road road) {
        if (!canSynchronize(network, road)) {
            return 0;
        }
        List<String> changedNodeIds = publishJunctionElevations(network, road);
        applySharedJunctionConstraints(network, road);
        int changed = changedNodeIds.size();
        for (String nodeId : changedNodeIds) {
            RoadNode node = network.getNode(nodeId);
            if (node == null) continue;
            for (String roadId : network.getDistinctRoadIdsAtNode(node.getId())) {
                Road connected = network.getRoad(roadId);
                if (connected != null && connected != road) {
                    changed += applySharedJunctionConstraints(network, connected);
                }
            }
        }
        return changed;
    }

    /** Publishes matching manual-profile PVIs into shared at-grade junction constraints. */
    public static List<String> publishJunctionElevations(RoadNetwork network, Road road) {
        if (!canSynchronize(network, road)
                || road.getEffectiveProfileSource() != ProfileSource.EDITED) {
            return List.of();
        }
        Map<String, Double> junctionStations = junctionStations(network, road);
        List<String> changedNodeIds = new ArrayList<>();
        for (PointOfVerticalIntersection pvi : road.getVerticalAlignment().getPvis()) {
            for (Map.Entry<String, Double> entry : junctionStations.entrySet()) {
                if (Math.abs(pvi.getStation() - entry.getValue()) > STATION_TOLERANCE) continue;
                RoadNode node = network.getNode(entry.getKey());
                if (node == null) continue;
                var evaluated = VerticalAlignmentGeometry.elevationAt(
                    road.getVerticalAlignment(), entry.getValue());
                if (evaluated.isEmpty()) continue;
                Double previous = node.getManualElevation();
                node.setManualElevation(
                    evaluated.getAsDouble(),
                    ManualElevationOrigin.PROFILE_PROPAGATED);
                if (previous == null || Math.abs(previous - node.getManualElevation()) > 1e-6) {
                    changedNodeIds.add(node.getId());
                }
            }
        }
        return List.copyOf(changedNodeIds);
    }

    public static int applySharedJunctionConstraints(RoadNetwork network, Road road) {
        if (!canSynchronize(network, road) || road.getEffectiveProfileSource() != ProfileSource.EDITED) {
            return 0;
        }
        Map<Double, Double> targets = new LinkedHashMap<>();
        int changed = 0;
        for (Map.Entry<String, Double> entry : junctionStations(network, road).entrySet()) {
            RoadNode node = network.getNode(entry.getKey());
            if (node == null || node.getManualElevation() == null) continue;
            var pvis = road.getVerticalAlignment().getPvis();
            int index = matchingPviIndex(pvis, entry.getValue());
            double targetStation = index >= 0 ? pvis.get(index).getStation() : entry.getValue();
            targets.put(targetStation, node.getManualElevation());
            var evaluated = VerticalAlignmentGeometry.elevationAt(
                road.getVerticalAlignment(), targetStation);
            if (index < 0 || pvis.get(index).getConstraint()
                    != VerticalControlPointConstraint.JUNCTION_FIXED
                    || evaluated.isEmpty()
                    || Math.abs(evaluated.getAsDouble() - node.getManualElevation()) > 1e-6) changed++;
        }
        if (!targets.isEmpty()) RoadProfileConstraintSynchronizer.setElevations(road, targets, false);
        return changed;
    }

    public static boolean isSharedJunctionAtStation(
            RoadNetwork network, Road road, double station) {
        return junctionStations(network, road).values().stream()
            .anyMatch(value -> Math.abs(value - station) <= STATION_TOLERANCE);
    }

    private static boolean canSynchronize(RoadNetwork network, Road road) {
        return network != null && road != null && road.getVerticalAlignment() != null
            && road.getVerticalAlignment().pviCount() >= 2
            && RoadStationing.isStationable(network, road);
    }

    public static Map<String, Double> junctionStations(RoadNetwork network, Road road) {
        Map<String, Double> result = new LinkedHashMap<>();
        if (network == null || road == null || !RoadStationing.isStationable(network, road)) return result;
        for (OrientedRoadSegment segment : RoadStationing.orientedSegments(network, road)) {
            addJunction(network, result, segment.entryNodeId(), segment.startStation());
            addJunction(network, result, segment.exitNodeId(), segment.endStation());
        }
        return result;
    }

    private static void addJunction(
            RoadNetwork network, Map<String, Double> result, String nodeId, double station) {
        RoadNode node = network.getNode(nodeId);
        if (node != null && node.isJunction() && !node.isGradeSeparated()) {
            result.putIfAbsent(nodeId, station);
        }
    }

    static int matchingPviIndex(List<PointOfVerticalIntersection> pvis, double station) {
        for (int i = 0; i < pvis.size(); i++) {
            if (Math.abs(pvis.get(i).getStation() - station) <= STATION_TOLERANCE) return i;
        }
        return -1;
    }
}
