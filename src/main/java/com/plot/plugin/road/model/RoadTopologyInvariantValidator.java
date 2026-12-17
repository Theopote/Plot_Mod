package com.plot.plugin.road.model;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * 校验单条 {@link Road} 是否满足拓扑不变量。
 * <p>
 * {@link RoadTopologyMode#LINEAR}：连通、无分叉、开放链（两个端点）。
 * {@link RoadTopologyMode#LOOP}：连通、无分叉、无开放端点。
 *
 * @see docs/decisions/0004-road-topology-invariant.md
 */
public final class RoadTopologyInvariantValidator {

    private RoadTopologyInvariantValidator() {
    }

    public static List<RoadTopologyViolation> validate(RoadNetwork network) {
        if (network == null) {
            return List.of();
        }
        List<RoadTopologyViolation> violations = new ArrayList<>();
        for (Road road : network.getRoads().values()) {
            violations.addAll(validateRoad(network, road));
        }
        return List.copyOf(violations);
    }

    public static List<RoadTopologyViolation> validateRoad(RoadNetwork network, Road road) {
        if (network == null || road == null) {
            return List.of();
        }
        List<RoadTopologyViolation> violations = new ArrayList<>();
        String roadId = road.getId();

        RoadSubgraph subgraph = RoadSubgraph.build(network, road);
        if (subgraph.edgeIds().isEmpty()) {
            return List.copyOf(violations);
        }

        if (subgraph.edgeIds().size() == 1) {
            maybeAddLoopOpen(violations, roadId, road, subgraph);
            maybeAddLinearCycleForSingleSelfLoop(violations, roadId, road, network, subgraph);
            return List.copyOf(violations);
        }

        if (subgraph.componentCount() > 1) {
            violations.add(new RoadTopologyViolation(roadId, RoadTopologyViolationKind.ROAD_DISCONNECTED));
            return List.copyOf(violations);
        }

        if (subgraph.hasBranching()) {
            violations.add(new RoadTopologyViolation(roadId, RoadTopologyViolationKind.ROAD_BRANCHING));
            return List.copyOf(violations);
        }

        if (subgraph.endpointCount() == 0 && road.getTopologyMode() != RoadTopologyMode.LOOP) {
            violations.add(new RoadTopologyViolation(roadId, RoadTopologyViolationKind.ROAD_CYCLE));
        }
        maybeAddLoopOpen(violations, roadId, road, subgraph);

        if (hasOrderMismatch(network, road, subgraph)) {
            violations.add(new RoadTopologyViolation(roadId, RoadTopologyViolationKind.ROAD_ORDER_MISMATCH));
        }

        return List.copyOf(violations);
    }

    private static void maybeAddLoopOpen(
            List<RoadTopologyViolation> violations,
            String roadId,
            Road road,
            RoadSubgraph subgraph) {
        if (road.getTopologyMode() == RoadTopologyMode.LOOP && subgraph.endpointCount() > 0) {
            violations.add(new RoadTopologyViolation(roadId, RoadTopologyViolationKind.ROAD_LOOP_OPEN));
        }
    }

    private static void maybeAddLinearCycleForSingleSelfLoop(
            List<RoadTopologyViolation> violations,
            String roadId,
            Road road,
            RoadNetwork network,
            RoadSubgraph subgraph) {
        if (road.getTopologyMode() == RoadTopologyMode.LOOP || subgraph.endpointCount() != 0) {
            return;
        }
        String edgeId = subgraph.edgeIds().iterator().next();
        RoadEdge edge = network.getEdge(edgeId);
        if (edge != null && edge.getStartNodeId().equals(edge.getEndNodeId())) {
            violations.add(new RoadTopologyViolation(roadId, RoadTopologyViolationKind.ROAD_CYCLE));
        }
    }

    /**
     * 若 Road 子图连通且无分叉，将 {@link Road#getOrderedSegmentIds()} 同步为
     * {@link RoadSegmentOrdering} 拓扑序（消除 {@link RoadTopologyViolationKind#ROAD_ORDER_MISMATCH}）。
     *
     * @return 是否改写了 storage 顺序
     */
    public static boolean syncStorageOrderIfMaintainable(RoadNetwork network, Road road) {
        if (network == null || road == null) {
            return false;
        }
        RoadSubgraph subgraph = RoadSubgraph.build(network, road);
        if (!subgraph.isMaintainableChain()) {
            return false;
        }
        List<String> topological = RoadSegmentOrdering.orderedSegmentIds(network, road);
        if (road.getOrderedSegmentIds().equals(topological)) {
            return false;
        }
        road.reorderSegments(topological);
        return true;
    }

    public static Map<RoadTopologyViolationKind, Integer> countByKind(RoadNetwork network) {
        EnumMap<RoadTopologyViolationKind, Integer> counts = new EnumMap<>(RoadTopologyViolationKind.class);
        for (RoadTopologyViolationKind kind : RoadTopologyViolationKind.values()) {
            counts.put(kind, 0);
        }
        for (RoadTopologyViolation violation : validate(network)) {
            counts.merge(violation.kind(), 1, Integer::sum);
        }
        return Map.copyOf(counts);
    }

    public static int countRoadsWithShapeViolations(RoadNetwork network) {
        if (network == null) {
            return 0;
        }
        Set<String> roadIds = new HashSet<>();
        for (RoadTopologyViolation violation : validate(network)) {
            if (violation.kind() == RoadTopologyViolationKind.ROAD_ORDER_MISMATCH) {
                continue;
            }
            roadIds.add(violation.roadId());
        }
        return roadIds.size();
    }

    private static boolean hasOrderMismatch(RoadNetwork network, Road road, RoadSubgraph subgraph) {
        if (!subgraph.isChainLike()) {
            return false;
        }
        List<String> stored = road.getOrderedSegmentIds();
        List<String> topological = RoadSegmentOrdering.orderedSegmentIds(network, road);
        return !stored.equals(topological);
    }

    private record RoadSubgraph(
            Set<String> edgeIds,
            Map<String, List<String>> nodeToEdgeIds,
            int componentCount,
            int endpointCount,
            boolean hasBranching) {

        static RoadSubgraph build(RoadNetwork network, Road road) {
            Map<String, List<String>> nodeToEdgeIds = new HashMap<>();
            Set<String> edgeIds = new HashSet<>();
            for (String segmentId : road.getOrderedSegmentIds()) {
                RoadEdge edge = network.getEdge(segmentId);
                if (edge == null) {
                    continue;
                }
                edgeIds.add(segmentId);
                nodeToEdgeIds
                    .computeIfAbsent(edge.getStartNodeId(), ignored -> new ArrayList<>())
                    .add(segmentId);
                nodeToEdgeIds
                    .computeIfAbsent(edge.getEndNodeId(), ignored -> new ArrayList<>())
                    .add(segmentId);
            }

            int componentCount = connectedComponentCount(nodeToEdgeIds, edgeIds, network);
            int endpoints = 0;
            boolean hasBranching = false;
            for (Map.Entry<String, List<String>> entry : nodeToEdgeIds.entrySet()) {
                String nodeId = entry.getKey();
                List<String> incident = entry.getValue();
                int degree = 0;
                for (String edgeId : incident) {
                    if (edgeIds.contains(edgeId)) {
                        degree++;
                    }
                }
                if (degree > 2) {
                    if (!isValidMaterializedStackCrossingNode(network, nodeId, edgeIds, degree)) {
                        hasBranching = true;
                    }
                } else if (degree == 1) {
                    endpoints++;
                }
            }

            return new RoadSubgraph(
                edgeIds,
                nodeToEdgeIds,
                componentCount,
                endpoints,
                hasBranching
            );
        }

        /**
         * 已物化的自交立交节点（同路 2 条下穿臂 + 2 条上跨臂 = 4 度）属于成对双层穿越，
         * 不构成道路分叉，允许继续沿下穿/上跨配对臂建桩与保留编辑纵断面。
         */
        private static boolean isValidMaterializedStackCrossingNode(
                RoadNetwork network,
                String nodeId,
                Set<String> roadEdgeIds,
                int degree) {
            if (network == null || nodeId == null || degree != 4) {
                return false;
            }
            RoadNode node = network.getNode(nodeId);
            if (node == null || !node.isStackGradeSeparated()) {
                return false;
            }
            Set<String> lower = node.getStackLowerEdgeIds();
            Set<String> upper = node.getStackUpperEdgeIds();
            if (lower.size() != 2 || upper.size() != 2) {
                return false;
            }
            for (String edgeId : lower) {
                if (!roadEdgeIds.contains(edgeId) || upper.contains(edgeId)) {
                    return false;
                }
            }
            for (String edgeId : upper) {
                if (!roadEdgeIds.contains(edgeId)) {
                    return false;
                }
            }
            return true;
        }

        boolean isChainLike() {
            return componentCount <= 1 && !hasBranching;
        }

        /** 连通且无分叉：可安全同步 storage 顺序（含 open chain 与 loop）。 */
        boolean isMaintainableChain() {
            return isChainLike();
        }

        private static int connectedComponentCount(
                Map<String, List<String>> nodeToEdgeIds,
                Set<String> roadEdgeIds,
                RoadNetwork network) {
            Set<String> visitedEdges = new HashSet<>();
            int components = 0;
            for (String seedEdgeId : roadEdgeIds) {
                if (visitedEdges.contains(seedEdgeId)) {
                    continue;
                }
                components++;
                bfsComponent(seedEdgeId, nodeToEdgeIds, roadEdgeIds, network, visitedEdges);
            }
            return components;
        }

        private static void bfsComponent(
                String seedEdgeId,
                Map<String, List<String>> nodeToEdgeIds,
                Set<String> roadEdgeIds,
                RoadNetwork network,
                Set<String> visitedEdges) {
            Queue<String> queue = new ArrayDeque<>();
            queue.add(seedEdgeId);
            visitedEdges.add(seedEdgeId);

            while (!queue.isEmpty()) {
                String edgeId = queue.poll();
                RoadEdge edge = network.getEdge(edgeId);
                if (edge == null) {
                    continue;
                }
                for (String nodeId : List.of(edge.getStartNodeId(), edge.getEndNodeId())) {
                    List<String> incident = nodeToEdgeIds.get(nodeId);
                    if (incident == null) {
                        continue;
                    }
                    for (String nextEdgeId : incident) {
                        if (!roadEdgeIds.contains(nextEdgeId) || visitedEdges.contains(nextEdgeId)) {
                            continue;
                        }
                        visitedEdges.add(nextEdgeId);
                        queue.add(nextEdgeId);
                    }
                }
            }
        }
    }
}
