package com.plot.plugin.road.pipeline.facility;

import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadDimensionUtils;
import com.plot.plugin.road.RoadJunctionGeometry;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.model.section.ResolvedCrossSection;

import java.util.ArrayList;
import java.util.List;

/**
 * 路口/端点附近的附属设施裁剪：跳过距节点一定距离内的采样点。
 */
public final class StationFacilityJunctionTrim {

    private static final double EPSILON = 1e-9;

    private StationFacilityJunctionTrim() {
    }

    public record FacilityEndpointTrim(double skipStart, double skipEnd) {

        public static final FacilityEndpointTrim NONE = new FacilityEndpointTrim(0.0, 0.0);

        public boolean shouldPlace(double localDistance, double edgeLength) {
            if (!Double.isFinite(localDistance) || !Double.isFinite(edgeLength) || edgeLength < 0.0) {
                return false;
            }
            if (skipStart + skipEnd >= edgeLength - EPSILON) {
                return false;
            }
            if (localDistance + EPSILON < skipStart) {
                return false;
            }
            if (localDistance > edgeLength - skipEnd + EPSILON) {
                return false;
            }
            return true;
        }
    }

    public static FacilityEndpointTrim forEdge(
            RoadNetwork network,
            Road road,
            RoadEdge edge,
            ResolvedCrossSection crossSection,
            RoadSystemConfig config,
            double unitsPerBlock) {
        if (network == null || edge == null || crossSection == null) {
            return FacilityEndpointTrim.NONE;
        }
        double edgeLength = edge.getLength();
        if (edgeLength <= EPSILON) {
            return FacilityEndpointTrim.NONE;
        }

        RoadNode startNode = network.getNode(edge.getStartNodeId());
        RoadNode endNode = network.getNode(edge.getEndNodeId());
        double skipStart = 0.0;
        double skipEnd = 0.0;

        if (startNode != null && shouldTrimAtEndpoint(network, road, edge, startNode)) {
            ResolvedCrossSection startSection = resolveSectionAtNode(network, road, edge, startNode, crossSection, config);
            skipStart = skipDistanceAtNode(network, startNode, edge, startSection, config, unitsPerBlock);
        }
        if (endNode != null && shouldTrimAtEndpoint(network, road, edge, endNode)) {
            ResolvedCrossSection endSection = resolveSectionAtNode(network, road, edge, endNode, crossSection, config);
            skipEnd = skipDistanceAtNode(network, endNode, edge, endSection, config, unitsPerBlock);
        }

        skipStart = clampSkip(skipStart, edgeLength);
        skipEnd = clampSkip(skipEnd, edgeLength);
        if (skipStart + skipEnd > edgeLength - EPSILON) {
            double half = edgeLength / 2.0;
            skipStart = Math.min(skipStart, half);
            skipEnd = Math.min(skipEnd, half);
        }
        return new FacilityEndpointTrim(skipStart, skipEnd);
    }

    static boolean shouldTrimAtEndpoint(
            RoadNetwork network,
            Road road,
            RoadEdge edge,
            RoadNode node) {
        if (node == null) {
            return false;
        }
        int degree = node.getDegree();
        if (degree >= 3) {
            return true;
        }
        if (degree <= 1) {
            return true;
        }
        return !isSameRoadInternalConnection(network, road, node);
    }

    public static boolean shouldTrimLightingAtNode(RoadNetwork network, Road road, String nodeId) {
        return !isSameRoadInternalConnection(network, road, network.getNode(nodeId));
    }

    static boolean isSameRoadInternalConnection(RoadNetwork network, Road road, RoadNode node) {
        if (network == null || road == null || node == null || node.getDegree() != 2) {
            return false;
        }
        for (String edgeId : node.getConnectedEdgeIds()) {
            RoadEdge connected = network.getEdge(edgeId);
            if (connected == null || connected.getRoadId() == null) {
                return false;
            }
            if (!connected.getRoadId().equals(road.getId())) {
                return false;
            }
        }
        return true;
    }

    private static double skipDistanceAtNode(
            RoadNetwork network,
            RoadNode node,
            RoadEdge edge,
            ResolvedCrossSection crossSection,
            RoadSystemConfig config,
            double unitsPerBlock) {
        double scale = unitsPerBlock > 1e-9 ? unitsPerBlock : 1.0;
        double baseSkipBlocks = Math.max(
            1.0,
            crossSection.carriagewayWidth + crossSection.outerBandBlockCount() + 0.5);

        if (node.isJunction()) {
            List<RoadEdge> connected = connectedEdges(network, node);
            if (!connected.isEmpty()) {
                baseSkipBlocks = Math.max(
                    baseSkipBlocks,
                    RoadJunctionGeometry.resolveEffectiveJunctionRadius(
                        connected,
                        connectedEdge -> RoadDimensionUtils.halfExtentFromCenter(
                            RoadModelUtils.resolveCrossSectionAtNode(network, connectedEdge, node.getId(), config)
                                .totalHardSurfaceWidthBlocks()),
                        RoadJunctionGeometry.DEFAULT_JUNCTION_RADIUS));
            }
        }

        return baseSkipBlocks * scale;
    }

    private static ResolvedCrossSection resolveSectionAtNode(
            RoadNetwork network,
            Road road,
            RoadEdge edge,
            RoadNode node,
            ResolvedCrossSection fallback,
            RoadSystemConfig config) {
        if (!com.plot.plugin.road.model.section.VariableCrossSectionResolver.hasVariableSections(road)) {
            return fallback;
        }
        ResolvedCrossSection resolved = RoadModelUtils.resolveCrossSectionAtNode(
            network, edge, node.getId(), config);
        return resolved != null ? resolved : fallback;
    }

    private static List<RoadEdge> connectedEdges(RoadNetwork network, RoadNode node) {
        List<RoadEdge> edges = new ArrayList<>();
        for (String edgeId : node.getConnectedEdgeIds()) {
            RoadEdge edge = network.getEdge(edgeId);
            if (edge != null) {
                edges.add(edge);
            }
        }
        return edges;
    }

    private static double clampSkip(double skip, double edgeLength) {
        if (!Double.isFinite(skip) || skip <= 0.0) {
            return 0.0;
        }
        return Math.min(skip, edgeLength);
    }
}
