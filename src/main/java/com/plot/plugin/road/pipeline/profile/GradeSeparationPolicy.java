package com.plot.plugin.road.pipeline.profile;

import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadGradeSeparationEvaluation;
import com.plot.plugin.road.RoadGradeSeparationEvaluator;
import com.plot.plugin.road.crossing.GradeSeparationClearance;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.RoadSlopeUtils;
import com.plot.core.terrain.TerrainSampler;

import java.util.ArrayList;
import java.util.List;

/**
 * Grade-separated crossing decisions: which road is elevated, clearance, forced endpoint heights.
 */
public final class GradeSeparationPolicy {
    private final ProfileEdgeContext context;

    public GradeSeparationPolicy(ProfileEdgeContext context) {
        this.context = context;
    }

    /**
     * Determines which road passes over at a grade-separated junction.
     * Manual {@link RoadNode#getElevatedRoadId()} wins; otherwise auto-select by natural height.
     */
    public String resolveElevatedRoadId(
            RoadNode node,
            RoadNetwork network,
            TerrainSampler terrain,
            NaturalRoadHeightAtNode naturalRoadHeight) {
        if (node == null || network == null || terrain == null || !node.isGradeSeparated()) {
            return null;
        }
        if (node.getElevatedRoadId() != null && !node.getElevatedRoadId().isBlank()) {
            return node.getElevatedRoadId();
        }

        RoadSystemConfig config = context.roadConfig();
        if (config != null) {
            RoadGradeSeparationEvaluation evaluation = context.evaluateGradeSeparation(node, network, terrain);
            if (evaluation != null) {
                String recommended = evaluation.recommendedElevatedRoadId();
                if (recommended != null) {
                    return recommended;
                }
            }
            return RoadGradeSeparationEvaluator.recommendElevatedRoadId(
                node, network, config, terrain, naturalRoadHeight);
        }

        List<String> roadIds = new ArrayList<>(network.getDistinctRoadIdsAtNode(node.getId()));
        if (roadIds.size() != 2) {
            return null;
        }

        String highestRoadId = null;
        int highestHeight = Integer.MIN_VALUE;
        for (String roadId : roadIds) {
            int naturalHeight = naturalRoadHeight.sample(node, network, terrain, roadId);
            if (naturalHeight > highestHeight) {
                highestHeight = naturalHeight;
                highestRoadId = roadId;
            }
        }
        return highestRoadId;
    }

    public Integer resolveElevatedCrossingHeight(
            RoadEdge edge,
            RoadNode node,
            RoadNetwork network,
            TerrainSampler terrain,
            NaturalRoadHeightAtNode naturalRoadHeight,
            NaturalEdgeHeightAtNode naturalEdgeHeight) {
        return resolveElevatedCrossingHeight(
            edge, node, network, terrain, naturalRoadHeight, naturalEdgeHeight, null);
    }

    public Integer resolveElevatedCrossingHeight(
            RoadEdge edge,
            RoadNode node,
            RoadNetwork network,
            TerrainSampler terrain,
            NaturalRoadHeightAtNode naturalRoadHeight,
            NaturalEdgeHeightAtNode naturalEdgeHeight,
            Integer networkUnderpassY) {
        if (node == null || edge == null || network == null) {
            return null;
        }
        if (node.isStackGradeSeparated()) {
            if (!node.isStackUpperEdge(edge.getId())) {
                return null;
            }
            int baseHeight = networkUnderpassY != null
                ? networkUnderpassY
                : computeStackCrossingBaseHeight(node, network, terrain, naturalEdgeHeight);
            return retainDesignedUpperHeight(network, edge, node,
                baseHeight + (int) Math.ceil(resolveStackCrossingClearance(node, network)));
        }
        if (!node.isGradeSeparated()) {
            return null;
        }
        String elevatedRoadId = resolveElevatedRoadId(node, network, terrain, naturalRoadHeight);
        if (elevatedRoadId == null || !elevatedRoadId.equals(edge.getRoadId())) {
            return null;
        }
        int baseHeight = networkUnderpassY != null
            ? networkUnderpassY
            : computeCrossingBaseHeight(node, network, terrain, elevatedRoadId, naturalEdgeHeight);
        return retainDesignedUpperHeight(network, edge, node,
            baseHeight + (int) Math.ceil(resolveCrossingClearance(node, network, elevatedRoadId)));
    }

    private int retainDesignedUpperHeight(
            RoadNetwork network, RoadEdge edge, RoadNode node, int minimumHeight) {
        var designed = VerticalAlignmentEndpointHeight.atNode(network, edge, node, context.roadConfig());
        return designed.isPresent() ? Math.max(minimumHeight, designed.getAsInt()) : minimumHeight;
    }

    /**
     * 立交节点上跨道路采用已确认设计纵断面（EDITED/FLAT）时，返回下穿 AUTO 道路
     * 满足净空所需的最高允许标高 {@code upperDesignedY - ceil(clearance)}；无设计约束时返回 null。
     */
    Integer resolveMaxAutoUnderpassHeight(
            RoadNode node,
            RoadNetwork network,
            TerrainSampler terrain,
            NaturalRoadHeightAtNode naturalRoadHeight) {
        if (node == null || network == null) {
            return null;
        }
        Integer minUpperDesignedY = null;
        int clearanceBlocks;
        if (node.isStackGradeSeparated()) {
            for (String edgeId : node.getStackUpperEdgeIds()) {
                RoadEdge upperEdge = network.getEdge(edgeId);
                if (upperEdge == null) {
                    continue;
                }
                var designed = VerticalAlignmentEndpointHeight.atNode(
                    network, upperEdge, node, context.roadConfig());
                if (designed.isPresent()) {
                    minUpperDesignedY = minUpperDesignedY == null
                        ? designed.getAsInt()
                        : Math.min(minUpperDesignedY, designed.getAsInt());
                }
            }
            if (minUpperDesignedY == null) {
                return null;
            }
            clearanceBlocks = (int) Math.ceil(resolveStackCrossingClearance(node, network));
            return minUpperDesignedY - clearanceBlocks;
        }
        if (!node.isGradeSeparated()) {
            return null;
        }
        String elevatedRoadId = resolveElevatedRoadId(node, network, terrain, naturalRoadHeight);
        if (elevatedRoadId == null || elevatedRoadId.isBlank()) {
            return null;
        }
        for (String edgeId : node.getConnectedEdgeIds()) {
            RoadEdge connectedEdge = network.getEdge(edgeId);
            if (connectedEdge == null || !elevatedRoadId.equals(connectedEdge.getRoadId())) {
                continue;
            }
            var designed = VerticalAlignmentEndpointHeight.atNode(
                network, connectedEdge, node, context.roadConfig());
            if (designed.isPresent()) {
                minUpperDesignedY = minUpperDesignedY == null
                    ? designed.getAsInt()
                    : Math.min(minUpperDesignedY, designed.getAsInt());
            }
        }
        if (minUpperDesignedY == null) {
            return null;
        }
        clearanceBlocks = (int) Math.ceil(resolveCrossingClearance(node, network, elevatedRoadId));
        return minUpperDesignedY - clearanceBlocks;
    }

    /**
     * Endpoint override for profile solving: elevated crossing height or manual node elevation.
     */
    public Integer resolveForcedEndpointHeight(
            RoadNode node,
            RoadNetwork network,
            RoadEdge edge,
            TerrainSampler terrain,
            boolean applyGradeSeparation,
            NaturalRoadHeightAtNode naturalRoadHeight,
            NaturalEdgeHeightAtNode naturalEdgeHeight) {
        return resolveForcedEndpointHeight(
            node, network, edge, terrain, applyGradeSeparation,
            naturalRoadHeight, naturalEdgeHeight, null);
    }

    public Integer resolveForcedEndpointHeight(
            RoadNode node,
            RoadNetwork network,
            RoadEdge edge,
            TerrainSampler terrain,
            boolean applyGradeSeparation,
            NaturalRoadHeightAtNode naturalRoadHeight,
            NaturalEdgeHeightAtNode naturalEdgeHeight,
            Integer networkUnderpassY) {
        if (node == null) {
            return null;
        }
        if (applyGradeSeparation) {
            Integer elevated = resolveElevatedCrossingHeight(
                edge, node, network, terrain, naturalRoadHeight, naturalEdgeHeight, networkUnderpassY);
            if (elevated != null) {
                return elevated;
            }
        }
        if (node.getManualElevation() != null) {
            var origin = node.getManualElevationOrigin();
            // Shared with pass-1: yieldable locks defer to design on this edge, else null so
            // ProfileEndpointHeightResolver can apply first-pass networkY (AUTO+EDITED agree).
            if (ElevationLockAuthority.yieldsToDesignOrNetwork(origin)) {
                var designed = VerticalAlignmentEndpointHeight.atNode(
                    network, edge, node, context.roadConfig());
                if (designed.isPresent()) {
                    return designed.getAsInt();
                }
                return null;
            }
            // USER (and unknown) remain hard.
            return node.getManualElevation().intValue();
        }
        return null;
    }

    public boolean shouldExcludeElevatedRoadFromNaturalConsensus(
            RoadNode node,
            RoadEdge edge,
            RoadNetwork network,
            TerrainSampler terrain,
            NaturalRoadHeightAtNode naturalRoadHeight) {
        if (node == null || edge == null) {
            return false;
        }
        if (node.isStackGradeSeparated()) {
            return node.isStackUpperEdge(edge.getId());
        }
        if (!node.isGradeSeparated()) {
            return false;
        }
        String elevatedRoadId = resolveElevatedRoadId(node, network, terrain, naturalRoadHeight);
        return elevatedRoadId != null && elevatedRoadId.equals(edge.getRoadId());
    }

    private int computeCrossingBaseHeight(
            RoadNode node,
            RoadNetwork network,
            TerrainSampler terrain,
            String elevatedRoadId,
            NaturalEdgeHeightAtNode naturalEdgeHeight) {
        if (node.getManualElevation() != null) {
            return node.getManualElevation().intValue();
        }
        List<Integer> heights = new ArrayList<>();
        for (String edgeId : node.getConnectedEdgeIds()) {
            RoadEdge connectedEdge = network.getEdge(edgeId);
            if (connectedEdge == null || elevatedRoadId.equals(connectedEdge.getRoadId())) {
                continue;
            }
            heights.add(naturalEdgeHeight.sample(connectedEdge, node, network, terrain));
        }
        if (heights.isEmpty()) {
            return context.groundHeightAtNode(terrain, node, network);
        }
        return RoadSlopeUtils.averageJunctionHeight(heights);
    }

    private int computeStackCrossingBaseHeight(
            RoadNode node,
            RoadNetwork network,
            TerrainSampler terrain,
            NaturalEdgeHeightAtNode naturalEdgeHeight) {
        if (node.getManualElevation() != null) {
            return node.getManualElevation().intValue();
        }
        List<Integer> heights = new ArrayList<>();
        for (String edgeId : node.getStackLowerEdgeIds()) {
            RoadEdge connectedEdge = network.getEdge(edgeId);
            if (connectedEdge == null) {
                continue;
            }
            heights.add(naturalEdgeHeight.sample(connectedEdge, node, network, terrain));
        }
        if (heights.isEmpty()) {
            return context.groundHeightAtNode(terrain, node, network);
        }
        return RoadSlopeUtils.averageJunctionHeight(heights);
    }

    private double resolveCrossingClearance(RoadNode node, RoadNetwork network, String elevatedRoadId) {
        return GradeSeparationClearance.forNode(
            node.getCrossingClearance(),
            node,
            network,
            elevatedRoadId,
            context.roadConfig());
    }

    private double resolveStackCrossingClearance(RoadNode node, RoadNetwork network) {
        // 自交立交：上下同路，净空取该路隧道净高
        String roadId = null;
        for (String edgeId : node.getConnectedEdgeIds()) {
            RoadEdge edge = network != null ? network.getEdge(edgeId) : null;
            if (edge != null && edge.getRoadId() != null) {
                roadId = edge.getRoadId();
                break;
            }
        }
        return GradeSeparationClearance.resolve(
            node.getStackCrossingClearance(),
            network != null && roadId != null ? network.getRoad(roadId) : null,
            context.roadConfig());
    }

    @FunctionalInterface
    public interface NaturalRoadHeightAtNode {
        int sample(RoadNode node, RoadNetwork network, TerrainSampler terrain, String roadId);
    }

    @FunctionalInterface
    public interface NaturalEdgeHeightAtNode {
        int sample(RoadEdge edge, RoadNode node, RoadNetwork network, TerrainSampler terrain);
    }
}
