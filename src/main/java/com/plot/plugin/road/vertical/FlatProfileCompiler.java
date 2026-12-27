package com.plot.plugin.road.vertical;

import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.station.OrientedRoadSegment;
import com.plot.plugin.road.station.RoadStationing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

/** Compiles {@link FlatVerticalIntent} into an evaluable {@link RoadVerticalAlignment}. */
public final class FlatProfileCompiler {

    private static final double EPSILON = 1e-6;

    /** V-08: Structured compile output carrying grade feasibility and clamped constraint count. */
    public record CompileResult(
            RoadVerticalAlignment alignment,
            boolean feasible,
            double maxAbsGradePercent,
            int clampedConstraintCount) {
        public boolean hasAlignment() {
            return alignment != null;
        }
    }

    private record JunctionConstraint(String nodeId, double station, double elevation) { }

    private record InfluenceInterval(double start, double end) { }

    private FlatProfileCompiler() {
    }

    public static RoadVerticalAlignment compile(
            RoadNetwork network,
            Road road,
            FlatVerticalIntent intent,
            double maxGradePercent) {
        return compile(network, road, intent, maxGradePercent, null);
    }

    public static RoadVerticalAlignment compile(
            RoadNetwork network,
            Road road,
            FlatVerticalIntent intent,
            double maxGradePercent,
            com.plot.plugin.config.RoadSystemConfig config) {
        if (network == null || road == null || intent == null) {
            return null;
        }
        CompileResult result = compileDetailed(network, road, intent, maxGradePercent, config);
        if (result.hasAlignment()) {
            return result.alignment();
        }
        return VerticalProfileDesignRules.flatAlignment(1.0, intent.getBaseElevation());
    }

    public static CompileResult compileDetailed(
            RoadNetwork network,
            Road road,
            FlatVerticalIntent intent,
            double maxGradePercent,
            com.plot.plugin.config.RoadSystemConfig config) {
        if (network == null || road == null || intent == null) {
            return new CompileResult(null, false, Double.NaN, 0);
        }
        double roadLength = RoadStationing.canonicalLength(network, road);
        if (!Double.isFinite(roadLength) || roadLength <= EPSILON) {
            return new CompileResult(null, false, Double.NaN, 0);
        }

        double base = intent.getBaseElevation();
        // 无局部 override 时保持严格水平；节点 manualElevation 不再把绿线拉弯。
        boolean hasStack = network.stackCrossingsForRoad(road.getId()).stream()
            .anyMatch(stack -> stack.type() == com.plot.plugin.road.crossing.CrossingType.GRADE_SEPARATED);
        if (!intent.hasIntersectionOverrides() && !hasStack) {
            return new CompileResult(VerticalProfileDesignRules.flatAlignment(roadLength, base), true, 0.0, 0);
        }
        Map<String, Double> junctionStations = collectJunctionStations(network, road, intent);
        List<JunctionConstraint> constraints = new ArrayList<>();
        int clampedCount = 0;
        for (Map.Entry<String, Double> entry : junctionStations.entrySet()) {
            if (!intent.hasIntersectionOverrides() && !entry.getKey().startsWith("stack:")) continue;
            double rawStation = entry.getValue();
            if (!Double.isFinite(rawStation)) {
                clampedCount++;
                continue;
            }
            double clampedStation = Math.clamp(rawStation, 0.0, roadLength);
            if (Math.abs(clampedStation - rawStation) > EPSILON) {
                clampedCount++;
            }
            double elevation = resolveJunctionElevation(
                entry.getKey(), rawStation, base, intent, network, config);
            if (Math.abs(elevation - base) > EPSILON || intent.hasOverride(entry.getKey())
                    || (hasStack && entry.getKey().startsWith("stack:"))) {
                constraints.add(new JunctionConstraint(entry.getKey(), clampedStation, elevation));
            }
        }
        constraints.sort(Comparator.comparingDouble(JunctionConstraint::station));

        List<PointOfVerticalIntersection> pvis = new ArrayList<>();
        pvis.add(PointOfVerticalIntersection.of(0.0, base));
        double cursor = 0.0;
        for (List<JunctionConstraint> cluster
                : clusterConstraints(constraints, roadLength, base, maxGradePercent)) {
            cursor = compileCluster(pvis, cursor, roadLength, base, maxGradePercent, cluster);
        }
        if (roadLength > cursor + EPSILON) {
            appendFlatSegment(pvis, cursor, roadLength, base);
        } else if (!pvis.isEmpty()
                && Math.abs(pvis.getLast().getStation() - roadLength) > EPSILON) {
            mergeOrReplace(pvis, roadLength, base, false);
        }

        RoadVerticalAlignment compiled = new RoadVerticalAlignment(simplify(pvis));
        double maxAbsGrade = VerticalAlignmentGradeSmoother.maxAbsTangentGrade(compiled);
        boolean feasible = Double.isFinite(maxAbsGrade)
            && !VerticalAlignmentGradeSmoother.exceedsGradeLimit(compiled, (float) maxGradePercent);
        return new CompileResult(compiled, feasible, maxAbsGrade, clampedCount);
    }

    private static List<List<JunctionConstraint>> clusterConstraints(
            List<JunctionConstraint> constraints,
            double roadLength,
            double base,
            double maxGradePercent) {
        List<List<JunctionConstraint>> clusters = new ArrayList<>();
        List<JunctionConstraint> current = null;
        InfluenceInterval currentInterval = null;
        for (JunctionConstraint constraint : constraints) {
            InfluenceInterval interval = influenceInterval(
                constraint, roadLength, base, maxGradePercent);
            if (current == null) {
                current = new ArrayList<>();
                current.add(constraint);
                currentInterval = interval;
                continue;
            }
            if (currentInterval.end() + EPSILON >= interval.start()) {
                current.add(constraint);
                currentInterval = new InfluenceInterval(
                    currentInterval.start(),
                    Math.max(currentInterval.end(), interval.end()));
            } else {
                clusters.add(current);
                current = new ArrayList<>();
                current.add(constraint);
                currentInterval = interval;
            }
        }
        if (current != null) {
            clusters.add(current);
        }
        return clusters;
    }

    private static InfluenceInterval influenceInterval(
            JunctionConstraint constraint,
            double roadLength,
            double base,
            double maxGradePercent) {
        double required = VerticalProfileDesignRules.requiredRunLength(
            Math.abs(constraint.elevation() - base), maxGradePercent);
        boolean atEnd = Math.abs(constraint.station() - roadLength) <= EPSILON;
        double runBefore = constraint.station();
        double runAfter = atEnd ? 0.0 : roadLength - constraint.station();
        double transitionIn = cappedTransitionLength(
            runBefore, required);
        double transitionOut = atEnd
            ? 0.0
            : cappedTransitionLength(runAfter, required);
        double start = Math.max(0.0, constraint.station() - transitionIn);
        double end = atEnd ? roadLength : Math.min(roadLength, constraint.station() + transitionOut);
        return new InfluenceInterval(start, end);
    }

    private static double compileCluster(
            List<PointOfVerticalIntersection> pvis,
            double cursor,
            double roadLength,
            double base,
            double maxGradePercent,
            List<JunctionConstraint> cluster) {
        if (cluster.isEmpty()) {
            return cursor;
        }
        JunctionConstraint first = cluster.getFirst();
        JunctionConstraint last = cluster.getLast();

        double runBefore = first.station() - cursor;
        double requiredFirst = VerticalProfileDesignRules.requiredRunLength(
            Math.abs(first.elevation() - base), maxGradePercent);
        double transitionIn = cappedTransitionLength(
            runBefore, requiredFirst);

        boolean lastAtEnd = Math.abs(last.station() - roadLength) <= EPSILON;
        double runAfter = lastAtEnd ? 0.0 : roadLength - last.station();
        double requiredLast = VerticalProfileDesignRules.requiredRunLength(
            Math.abs(last.elevation() - base), maxGradePercent);
        double transitionOut = lastAtEnd
            ? 0.0
            : cappedTransitionLength(runAfter, requiredLast);

        double clusterStart = Math.max(cursor, first.station() - transitionIn);
        double clusterEnd = lastAtEnd ? roadLength : Math.min(roadLength, last.station() + transitionOut);

        if (clusterStart > cursor + EPSILON) {
            appendFlatSegment(pvis, cursor, clusterStart, base);
        }
        if (clusterStart + EPSILON < first.station()) {
            mergeOrReplace(pvis, clusterStart, base, false);
        }
        mergeOrReplace(pvis, first.station(), first.elevation(), true);
        for (int i = 1; i < cluster.size(); i++) {
            JunctionConstraint constraint = cluster.get(i);
            mergeOrReplace(pvis, constraint.station(), constraint.elevation(), true);
        }
        if (!lastAtEnd && clusterEnd > last.station() + EPSILON) {
            mergeOrReplace(pvis, clusterEnd, base, false);
            return clusterEnd;
        }
        return lastAtEnd ? roadLength : Math.max(cursor, last.station());
    }

    private static Map<String, Double> collectJunctionStations(
            RoadNetwork network,
            Road road,
            FlatVerticalIntent intent) {
        Map<String, Double> stations = new LinkedHashMap<>(
            VerticalAlignmentJunctionSynchronizer.junctionStations(network, road));
        for (OrientedRoadSegment segment : RoadStationing.orientedSegments(network, road)) {
            addGradeSeparatedStation(network, stations, segment.entryNodeId(), segment.startStation());
            addGradeSeparatedStation(network, stations, segment.exitNodeId(), segment.endStation());
        }
        for (var crossing : network.crossingsForRoad(road.getId())) {
            stations.put("crossing:" + crossing.id(), crossing.stationOn(road.getId()));
        }
        for (var stack : network.stackCrossingsForRoad(road.getId())) {
            stations.put("stack:" + stack.id() + ":" + stack.stationA(), stack.stationA());
            stations.put("stack:" + stack.id() + ":" + stack.stationB(), stack.stationB());
        }
        if (intent != null) {
            for (String nodeId : intent.getIntersectionOverrides().keySet()) {
                stationAtNode(network, road, nodeId).ifPresent(station -> stations.putIfAbsent(nodeId, station));
            }
        }
        return stations;
    }

    private static OptionalDouble stationAtNode(RoadNetwork network, Road road, String nodeId) {
        for (OrientedRoadSegment segment : RoadStationing.orientedSegments(network, road)) {
            OptionalDouble station = segment.roadStationAtNode(nodeId);
            if (station.isPresent()) {
                return station;
            }
        }
        return OptionalDouble.empty();
    }

    private static void addGradeSeparatedStation(
            RoadNetwork network,
            Map<String, Double> stations,
            String nodeId,
            double station) {
        RoadNode node = network.getNode(nodeId);
        if (node != null && node.isGradeSeparated()) {
            stations.putIfAbsent(nodeId, station);
        }
    }

    static double resolveJunctionElevation(
            String nodeId,
            double base,
            FlatVerticalIntent intent,
            RoadNetwork network) {
        return resolveJunctionElevation(nodeId, Double.NaN, base, intent, network, null);
    }

    static double resolveJunctionElevation(
            String nodeId,
            double station,
            double base,
            FlatVerticalIntent intent,
            RoadNetwork network,
            com.plot.plugin.config.RoadSystemConfig config) {
        Double override = intent.getIntersectionOverride(nodeId);
        if (override != null) {
            return override;
        }
        if (nodeId.startsWith("node:")) nodeId = nodeId.substring(5);
        if (nodeId.startsWith("crossing:")) {
            var crossing = network.getCrossing(nodeId.substring(9));
            if (crossing != null && crossing.sharedElevation() != null) return crossing.sharedElevation();
            return base;
        }
        if (nodeId.startsWith("stack:")) {
            int split = nodeId.lastIndexOf(':');
            if (split <= 6) return base;
            var stack = network.getStackCrossing(nodeId.substring(6, split));
            if (stack == null || stack.type() != com.plot.plugin.road.crossing.CrossingType.GRADE_SEPARATED) {
                return base;
            }
            double parsedStation = Double.isFinite(station) ? station : parseStationOrNaN(nodeId.substring(split + 1));
            if (!Double.isFinite(parsedStation)
                    || Math.abs(parsedStation - stack.resolvedUpperStation()) > EPSILON) {
                return base;
            }
            return base + com.plot.plugin.road.crossing.GradeSeparationClearance.resolve(
                stack.crossingClearance(), network.getRoad(stack.roadId()), config);
        }
        RoadNode node = network.getNode(nodeId);
        if (node != null && node.getManualElevation() != null) {
            return node.getManualElevation();
        }
        return base;
    }

    private static double parseStationOrNaN(String raw) {
        if (raw == null || raw.isBlank()) {
            return Double.NaN;
        }
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException ignored) {
            return Double.NaN;
        }
    }

    private static double cappedTransitionLength(
            double incomingRun,
            double required) {
        double safeRun = Math.max(0.0, incomingRun);
        double suggested = VerticalProfileDesignRules.MIN_GRADE_RUN_LENGTH;
        double length = Math.max(suggested, required);
        if (!Double.isFinite(length) || length <= EPSILON) {
            return Math.clamp(Double.isFinite(required) ? required : 0.0, 0.0, safeRun);
        }
        return Math.min(length, safeRun);
    }

    private static void appendFlatSegment(
            List<PointOfVerticalIntersection> pvis,
            double fromStation,
            double toStation,
            double elevation) {
        if (toStation <= fromStation + EPSILON) {
            return;
        }
        mergeOrReplace(pvis, fromStation, elevation, false);
        mergeOrReplace(pvis, toStation, elevation, false);
    }

    private static void mergeOrReplace(
            List<PointOfVerticalIntersection> pvis,
            double station,
            double elevation,
            boolean junctionFixed) {
        for (int i = 0; i < pvis.size(); i++) {
            PointOfVerticalIntersection existing = pvis.get(i);
            if (Math.abs(existing.getStation() - station) <= EPSILON) {
                // 平坦铺段不得覆盖交叉口锁定标高。
                if (!junctionFixed
                        && existing.getConstraint() == VerticalControlPointConstraint.JUNCTION_FIXED) {
                    return;
                }
                pvis.set(i, junctionFixed
                    ? new PointOfVerticalIntersection(
                        station, elevation, null, VerticalControlPointConstraint.JUNCTION_FIXED)
                    : PointOfVerticalIntersection.of(station, elevation));
                return;
            }
        }
        pvis.add(junctionFixed
            ? new PointOfVerticalIntersection(
                station, elevation, null, VerticalControlPointConstraint.JUNCTION_FIXED)
            : PointOfVerticalIntersection.of(station, elevation));
        pvis.sort(Comparator.comparingDouble(PointOfVerticalIntersection::getStation));
    }

    private static List<PointOfVerticalIntersection> simplify(List<PointOfVerticalIntersection> pvis) {
        if (pvis.size() < 2) {
            return pvis;
        }
        List<PointOfVerticalIntersection> simplified = new ArrayList<>();
        simplified.add(pvis.getFirst());
        for (int i = 1; i < pvis.size(); i++) {
            PointOfVerticalIntersection current = pvis.get(i);
            PointOfVerticalIntersection previous = simplified.getLast();
            boolean sameStation = Math.abs(previous.getStation() - current.getStation()) <= EPSILON;
            boolean sameElevation = Math.abs(previous.getElevation() - current.getElevation()) <= EPSILON;
            if (sameStation) {
                if (current.getConstraint() == VerticalControlPointConstraint.JUNCTION_FIXED) {
                    simplified.set(simplified.size() - 1, current);
                }
                continue;
            }
            if (sameElevation
                    && previous.getConstraint() != VerticalControlPointConstraint.JUNCTION_FIXED
                    && simplified.size() >= 2
                    && Math.abs(simplified.get(simplified.size() - 2).getElevation() - current.getElevation())
                        <= EPSILON) {
                simplified.removeLast();
            }
            simplified.add(current);
        }
        return simplified;
    }
}
