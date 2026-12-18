package com.plot.plugin.road.crossing;

import com.plot.api.geometry.Vec2d;
import com.plot.plugin.road.RoadGeometryUtils;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.vertical.VerticalAlignmentGeometry;

import java.util.OptionalDouble;

/**
 * 根据已有设计纵断面判断交叉是平交还是立交。
 * 两路在交点处高差达到净空才标立交；没有纵断面或高差不足时保持平交。
 * <p>
 * 若交点处拓扑/UI 已标记立交，则优先保留该立交身份，避免 AT_GRADE 物化误清元数据。
 */
public final class CrossingGradeClassifier {
    private static final double EPSILON = 1e-9;
    private static final double NODE_MATCH_TOLERANCE = 0.5;
    private static final double MIN_SKEW_SIN_THETA = 0.15;
    private static final double MAX_OVERLAP_HALF_SPAN = 20.0;

    private CrossingGradeClassifier() {
    }

    /** @deprecated Pass {@link com.plot.plugin.config.RoadSystemConfig} explicitly. */
    @Deprecated
    public static RoadCrossing classifyTwoRoad(
            RoadNetwork network,
            String roadAId,
            double stationA,
            String roadBId,
            double stationB,
            Vec2d position) {
        return classifyTwoRoad(network, roadAId, stationA, roadBId, stationB, position, null);
    }

    public static RoadCrossing classifyTwoRoad(
            RoadNetwork network,
            String roadAId,
            double stationA,
            String roadBId,
            double stationB,
            Vec2d position,
            com.plot.plugin.config.RoadSystemConfig config) {
        OptionalDouble elevationA = designedElevation(network, roadAId, stationA);
        OptionalDouble elevationB = designedElevation(network, roadBId, stationB);
        if (elevationA.isPresent() && elevationB.isPresent()) {
            double delta = elevationA.getAsDouble() - elevationB.getAsDouble();
            double centerSeparation = Math.abs(delta);
            String elevatedRoadId = delta > 0.0 ? roadAId : roadBId;
            String underpassRoadId = delta > 0.0 ? roadBId : roadAId;
            double required = GradeSeparationClearance.fromUnderpassRoad(
                network.getRoad(underpassRoadId), config);
            double edgeSeparation = minimumOverlapSeparation(
                network, roadAId, stationA, roadBId, stationB, delta >= 0.0);
            double effectiveSeparation = Double.isFinite(edgeSeparation)
                ? Math.min(centerSeparation, edgeSeparation)
                : centerSeparation;
            if (effectiveSeparation + EPSILON >= required) {
                // Use the designed vertical separation as underpass clearance so auto-detect
                // does not shrink a taller edited profile back to the tunnel clear-height default.
                return RoadCrossing.gradeSeparated(
                    roadAId, stationA, roadBId, stationB, position, elevatedRoadId, effectiveSeparation);
            }
        }
        RoadCrossing fromNode = classifyFromExistingGradeSeparatedNode(
            network, roadAId, stationA, roadBId, stationB, position, config);
        if (fromNode != null) {
            return fromNode;
        }
        return RoadCrossing.atGrade(roadAId, stationA, roadBId, stationB, position);
    }

    /**
     * Topology / UI grade-separation on a co-located junction is authoritative when profiles
     * do not already imply grade separation. Prevents AT_GRADE materialization from wiping it.
     */
    private static RoadCrossing classifyFromExistingGradeSeparatedNode(
            RoadNetwork network,
            String roadAId,
            double stationA,
            String roadBId,
            double stationB,
            Vec2d position,
            com.plot.plugin.config.RoadSystemConfig config) {
        if (network == null || position == null) {
            return null;
        }
        for (RoadNode node : network.getNodes().values()) {
            if (node == null || !node.isGradeSeparated() || node.getPosition() == null) {
                continue;
            }
            if (!RoadGeometryUtils.pointsNear(node.getPosition(), position, NODE_MATCH_TOLERANCE)) {
                continue;
            }
            String elevated = node.getElevatedRoadId();
            if (elevated != null && !elevated.isBlank()
                    && !elevated.equals(roadAId) && !elevated.equals(roadBId)) {
                continue;
            }
            Double clearance = node.getCrossingClearance();
            double resolvedClearance = GradeSeparationClearance.forNode(
                clearance, node, network, elevated, config);
            return RoadCrossing.gradeSeparated(
                roadAId,
                stationA,
                roadBId,
                stationB,
                position,
                elevated,
                resolvedClearance);
        }
        return null;
    }

    /** @deprecated Pass {@link com.plot.plugin.config.RoadSystemConfig} explicitly. */
    @Deprecated
    public static RoadStackCrossing classifyStack(
            RoadNetwork network,
            String roadId,
            double stationA,
            double stationB,
            Vec2d position) {
        return classifyStack(network, roadId, stationA, stationB, position, null);
    }

    public static RoadStackCrossing classifyStack(
            RoadNetwork network,
            String roadId,
            double stationA,
            double stationB,
            Vec2d position,
            com.plot.plugin.config.RoadSystemConfig config) {
        OptionalDouble elevationA = designedElevation(network, roadId, stationA);
        OptionalDouble elevationB = designedElevation(network, roadId, stationB);
        if (elevationA.isEmpty() || elevationB.isEmpty()) {
            return RoadStackCrossing.atGrade(roadId, stationA, stationB, position);
        }
        double delta = elevationA.getAsDouble() - elevationB.getAsDouble();
        double centerSeparation = Math.abs(delta);
        double edgeSeparation = minimumOverlapSeparation(
            network, roadId, stationA, roadId, stationB, delta >= 0.0);
        double effectiveSeparation = Double.isFinite(edgeSeparation)
            ? Math.min(centerSeparation, edgeSeparation)
            : centerSeparation;
        double required = GradeSeparationClearance.fromUnderpassRoad(
            network.getRoad(roadId), config);
        if (effectiveSeparation + EPSILON < required) {
            return RoadStackCrossing.atGrade(roadId, stationA, stationB, position);
        }
        double lowerStation = delta < 0.0 ? stationA : stationB;
        double upperStation = delta < 0.0 ? stationB : stationA;
        return RoadStackCrossing.gradeSeparated(
            roadId, lowerStation, upperStation, position, effectiveSeparation);
    }

    /**
     * 两路在交点处设计高差是否达到下穿道路隧道净高。
     * @deprecated Pass {@link com.plot.plugin.config.RoadSystemConfig} explicitly.
     */
    @Deprecated
    public static boolean profileSuggestsGradeSeparation(
            RoadNetwork network,
            String roadAId,
            double stationA,
            String roadBId,
            double stationB) {
        return profileSuggestsGradeSeparation(network, roadAId, stationA, roadBId, stationB, null);
    }

    public static boolean profileSuggestsGradeSeparation(
            RoadNetwork network,
            String roadAId,
            double stationA,
            String roadBId,
            double stationB,
            com.plot.plugin.config.RoadSystemConfig config) {
        OptionalDouble elevationA = designedElevation(network, roadAId, stationA);
        OptionalDouble elevationB = designedElevation(network, roadBId, stationB);
        if (elevationA.isEmpty() || elevationB.isEmpty()) {
            return false;
        }
        double delta = elevationA.getAsDouble() - elevationB.getAsDouble();
        String underpassRoadId = delta > 0.0 ? roadBId : roadAId;
        double required = GradeSeparationClearance.fromUnderpassRoad(
            network.getRoad(underpassRoadId), config);
        double centerSeparation = Math.abs(delta);
        double edgeSeparation = minimumOverlapSeparation(
            network, roadAId, stationA, roadBId, stationB, delta >= 0.0);
        double effectiveSeparation = Double.isFinite(edgeSeparation)
            ? Math.min(centerSeparation, edgeSeparation)
            : centerSeparation;
        return effectiveSeparation + EPSILON >= required;
    }

    /**
     * V-03: Computes the minimum vertical separation across the crossing overlap corners
     * accounting for both corridor widths and skew crossing angle.
     */
    public static double minimumOverlapSeparation(
            RoadNetwork network,
            String roadAId,
            double stationA,
            String roadBId,
            double stationB,
            boolean aIsUpper) {
        if (network == null || roadAId == null || roadBId == null) {
            return Double.NaN;
        }
        Road roadA = network.getRoad(roadAId);
        Road roadB = network.getRoad(roadBId);
        if (roadA == null || roadB == null
                || !VerticalAlignmentGeometry.isEvaluable(roadA.getVerticalAlignment())
                || !VerticalAlignmentGeometry.isEvaluable(roadB.getVerticalAlignment())) {
            return Double.NaN;
        }
        double halfWidthA = Math.max(0.5, (roadA.getWidth() != null ? roadA.getWidth() : 7) * 0.5);
        double halfWidthB = Math.max(0.5, (roadB.getWidth() != null ? roadB.getWidth() : 7) * 0.5);
        double sinTheta = crossingSinTheta(network, roadA, stationA, roadB, stationB);
        double spanA = Math.min(MAX_OVERLAP_HALF_SPAN, halfWidthB / sinTheta);
        double spanB = Math.min(MAX_OVERLAP_HALF_SPAN, halfWidthA / sinTheta);

        double startA = roadA.getVerticalAlignment().startStation();
        double endA = roadA.getVerticalAlignment().endStation();
        double startB = roadB.getVerticalAlignment().startStation();
        double endB = roadB.getVerticalAlignment().endStation();

        double minSep = Double.POSITIVE_INFINITY;
        double[] signs = {-1.0, 0.0, 1.0};
        for (double sa : signs) {
            double sA = Math.clamp(stationA + sa * spanA, startA, endA);
            var yA = VerticalAlignmentGeometry.elevationAt(roadA.getVerticalAlignment(), sA);
            if (yA.isEmpty()) continue;
            for (double sb : signs) {
                double sB = Math.clamp(stationB + sb * spanB, startB, endB);
                var yB = VerticalAlignmentGeometry.elevationAt(roadB.getVerticalAlignment(), sB);
                if (yB.isEmpty()) continue;
                double sep = aIsUpper ? (yA.getAsDouble() - yB.getAsDouble()) : (yB.getAsDouble() - yA.getAsDouble());
                if (sep < minSep) {
                    minSep = sep;
                }
            }
        }
        return Double.isFinite(minSep) ? minSep : Double.NaN;
    }

    private static double crossingSinTheta(
            RoadNetwork network,
            Road roadA,
            double stationA,
            Road roadB,
            double stationB) {
        Vec2d tanA = tangentAtStation(network, roadA, stationA);
        Vec2d tanB = tangentAtStation(network, roadB, stationB);
        if (tanA == null || tanB == null) {
            return 1.0;
        }
        double cross = Math.abs(tanA.x * tanB.y - tanA.y * tanB.x);
        return Math.clamp(cross, MIN_SKEW_SIN_THETA, 1.0);
    }

    private static Vec2d tangentAtStation(RoadNetwork network, Road road, double station) {
        var samples = com.plot.plugin.road.alignment.RoadPlanGeometry.resolveRoadCenterlineSamples(network, road);
        if (samples == null || samples.size() < 2) {
            return null;
        }
        for (int i = 1; i < samples.size(); i++) {
            var prev = samples.get(i - 1);
            var curr = samples.get(i);
            if (station <= curr.canonicalStation() + EPSILON || i == samples.size() - 1) {
                double dx = curr.position().x - prev.position().x;
                double dy = curr.position().y - prev.position().y;
                double len = Math.hypot(dx, dy);
                if (len > EPSILON) {
                    return new Vec2d(dx / len, dy / len);
                }
            }
        }
        return null;
    }

    static OptionalDouble designedElevation(RoadNetwork network, String roadId, double station) {
        if (network == null || roadId == null) {
            return OptionalDouble.empty();
        }
        Road road = network.getRoad(roadId);
        if (road == null) {
            return OptionalDouble.empty();
        }
        return VerticalAlignmentGeometry.elevationAt(road.getVerticalAlignment(), station);
    }
}
