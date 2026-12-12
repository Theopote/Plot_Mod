package com.plot.plugin.road.pipeline.profile;

import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadModelUtils;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.alignment.RoadPlanGeometry;
import com.plot.plugin.road.pipeline.geometry.PathSegment;
import com.plot.plugin.road.RoadSlopeUtils;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;

/**
 * First-pass network node elevation consensus from natural edge endpoint heights.
 */
public final class NetworkNodeElevationResolver {
    @FunctionalInterface
    public interface JunctionMismatchLogger {
        void logSignificantMismatch(String nodeId, List<Integer> samples, int spread, int resolvedHeight);
    }

    private final ProfileEdgeContext context;
    private final GradeSeparationPolicy gradeSeparation;
    private final NodeTargetHeightResolver nodeTargetHeights;
    private int lastPass2FastPathHits;

    public int lastPass2FastPathHits() {
        return lastPass2FastPathHits;
    }

    public NetworkNodeElevationResolver(
            ProfileEdgeContext context,
            GradeSeparationPolicy gradeSeparation,
            NodeTargetHeightResolver nodeTargetHeights) {
        this.context = context;
        this.gradeSeparation = gradeSeparation;
        this.nodeTargetHeights = nodeTargetHeights;
    }

    /**
     * Resolves unified node elevations for a second profile pass.
     * Grade-separated nodes store the underpass layer; elevated road heights are applied per-edge later.
     */
    public Map<String, Integer> resolve(
            RoadNetwork network,
            TerrainSampler terrain,
            JunctionMismatchLogger mismatchLogger) {
        return resolveDetailed(network, terrain, mismatchLogger).heights();
    }

    /**
     * Same as {@link #resolve} but retains hard design-conflict node IDs for generation gating.
     */
    public NetworkNodeElevationResult resolveDetailed(
            RoadNetwork network,
            TerrainSampler terrain,
            JunctionMismatchLogger mismatchLogger) {
        return resolveDetailed(network, terrain, mismatchLogger, RoadPreviewCancellationToken.none());
    }

    /**
     * Phase 2.6.4.2B.3 (B3-05): 支持协作式取消检查点的全网节点标高求解。
     */
    public NetworkNodeElevationResult resolveDetailed(
            RoadNetwork network,
            TerrainSampler terrain,
            JunctionMismatchLogger mismatchLogger,
            RoadPreviewCancellationToken cancellationToken) {
        return resolveDetailedInternal(network, terrain, mismatchLogger, true, cancellationToken);
    }

    /**
     * PGC01: 原始两遍求解参考入口（禁用 Pass 2 快速路径），用于等价性回归对照。
     */
    public NetworkNodeElevationResult resolveDetailedReferenceTwoPass(
            RoadNetwork network,
            TerrainSampler terrain,
            JunctionMismatchLogger mismatchLogger) {
        return resolveDetailedInternal(network, terrain, mismatchLogger, false, RoadPreviewCancellationToken.none());
    }

    private NetworkNodeElevationResult resolveDetailedInternal(
            RoadNetwork network,
            TerrainSampler terrain,
            JunctionMismatchLogger mismatchLogger,
            boolean allowPass2FastPath,
            RoadPreviewCancellationToken cancellationToken) {
        RoadPreviewCancellationToken cancel = cancellationToken != null
            ? cancellationToken
            : RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();
        Map<String, Integer> resolved = new LinkedHashMap<>();
        java.util.Set<String> hardConflicts = new java.util.LinkedHashSet<>();
        Map<String, List<Integer>> hardConflictSamples = new LinkedHashMap<>();
        if (network == null || terrain == null) {
            return NetworkNodeElevationResult.empty();
        }

        Map<String, Pass1EdgeMemo> pass1Memo = new LinkedHashMap<>();
        Map<String, List<Integer>> naturalHeightsByNode = collectNaturalHeights(
            network, terrain, Map.of(), pass1Memo, null, cancel);
        cancel.throwIfCancelled();
        DesignedElevationConsensus designed = collectDesignedTargets(network, terrain, cancel);
        designed.targets().forEach((id, y) -> naturalHeightsByNode.put(id, List.of(y)));
        cancel.throwIfCancelled();
        Map<String, List<JunctionFeasibleElevationResolver.ApproachConstraint>> approachConstraints =
            collectApproachConstraints(network, cancel);

        Integer uniformY = null;
        if (com.plot.plugin.road.vertical.NetworkElevationAuthority.isUniformFlat(network)) {
            uniformY = com.plot.plugin.road.vertical.NetworkElevationAuthority.effectiveUniformY(network);
        }

        for (RoadNode node : network.getNodes().values()) {
            cancel.throwIfCancelled();
            if (uniformY != null && (node == null || !node.isGradeSeparated())) {
                if (node != null) {
                    resolved.put(node.getId(), uniformY);
                }
                continue;
            }
            if (node.getManualElevation() != null) {
                int locked = node.getManualElevation().intValue();
                Integer designedY = designed.targets().get(node.getId());
                var origin = node.getManualElevationOrigin();
                if (ElevationLockAuthority.isHardUserLock(origin)) {
                    if (designed.conflicts().contains(node.getId())
                            || (designedY != null && designedY != locked)) {
                        // USER lock vs EDITED design hard conflict: integer Y must match.
                        hardConflicts.add(node.getId());
                        java.util.ArrayList<Integer> samples = new java.util.ArrayList<>();
                        samples.add(locked);
                        List<Integer> designedSamples = designed.conflictSamples()
                            .getOrDefault(node.getId(), List.of());
                        if (!designedSamples.isEmpty()) {
                            samples.addAll(designedSamples);
                        } else if (designedY != null) {
                            samples.add(designedY);
                        }
                        hardConflictSamples.put(node.getId(), List.copyOf(samples));
                        if (mismatchLogger != null) {
                            mismatchLogger.logSignificantMismatch(
                                node.getId(),
                                hardConflictSamples.get(node.getId()),
                                designedY != null ? Math.abs(designedY - locked) : 0,
                                locked);
                        }
                        continue;
                    }
                    resolved.put(node.getId(), locked);
                    continue;
                }
                // Yieldable locks (propagated / crossing / GS marker) yield to design consensus.
                if (designedY != null) {
                    resolved.put(node.getId(), designedY);
                    continue;
                }
                if (designed.conflicts().contains(node.getId())) {
                    hardConflicts.add(node.getId());
                    hardConflictSamples.put(
                        node.getId(),
                        designed.conflictSamples().getOrDefault(node.getId(), List.of()));
                    continue;
                }
                resolved.put(node.getId(), locked);
                continue;
            }
            // Two valid EDITED designs that disagree: never average into a fake consensus.
            if (designed.conflicts().contains(node.getId())) {
                List<Integer> conflictSamples = designed.conflictSamples().getOrDefault(node.getId(), List.of());
                hardConflicts.add(node.getId());
                hardConflictSamples.put(node.getId(), conflictSamples);
                if (mismatchLogger != null && !conflictSamples.isEmpty()) {
                    RoadSlopeUtils.JunctionHeightResolution resolution =
                        RoadSlopeUtils.resolveJunctionHeight(conflictSamples);
                    mismatchLogger.logSignificantMismatch(
                        node.getId(), conflictSamples, resolution.spread(), resolution.height());
                }
                continue;
            }
            List<Integer> samples = naturalHeightsByNode.getOrDefault(node.getId(), List.of());
            if (samples.isEmpty()) {
                if (!terrain.isChunkLoaded(node.getPosition())) {
                    continue;
                }
                resolved.put(node.getId(), context.groundHeightAtNode(terrain, node, network));
                continue;
            }
            RoadSlopeUtils.JunctionHeightResolution resolution =
                RoadSlopeUtils.resolveJunctionHeight(samples);
            if (resolution.isSignificantMismatch() && mismatchLogger != null) {
                mismatchLogger.logSignificantMismatch(
                    node.getId(), samples, resolution.spread(), resolution.height());
            }
            resolved.put(node.getId(), resolution.height());
        }
        hardConflicts.addAll(designed.conflicts());
        designed.conflictSamples().forEach(hardConflictSamples::putIfAbsent);

        java.util.Set<String> designedPinned = new java.util.LinkedHashSet<>(designed.targets().keySet());
        // Conflict nodes stay unresolved — refine must not invent an average for them.
        designedPinned.addAll(hardConflicts);
        // 立交上跨道路采用 EDITED/FLAT 设计曲线而下穿道路为 AUTO 且无硬锁时，
        // 将下穿 AUTO 节点标高压至不超过 upperDesignedY - ceil(clearance)，
        // 避免反推抬高上跨曲线导致 manual endpoint elevation conflict。
        Map<String, Integer> autoUnderpassCaps = new LinkedHashMap<>();
        GradeSeparationPolicy.NaturalRoadHeightAtNode naturalRoadHeightForCap =
            nodeTargetHeights.naturalRoadHeightAtNode();
        for (RoadNode node : network.getNodes().values()) {
            if (node == null || (!node.isGradeSeparated() && !node.isStackGradeSeparated())) {
                continue;
            }
            String nodeId = node.getId();
            Integer currentLowerY = resolved.get(nodeId);
            if (currentLowerY == null
                    || designed.targets().containsKey(nodeId)
                    || hardConflicts.contains(nodeId)) {
                continue;
            }
            if (node.getManualElevation() != null
                    && ElevationLockAuthority.isHardUserLock(node.getManualElevationOrigin())) {
                continue;
            }
            Integer maxLowerY = gradeSeparation.resolveMaxAutoUnderpassHeight(
                node, network, terrain, naturalRoadHeightForCap);
            if (maxLowerY != null && currentLowerY > maxLowerY) {
                resolved.put(nodeId, maxLowerY);
                naturalHeightsByNode.put(nodeId, List.of(maxLowerY));
                autoUnderpassCaps.put(nodeId, maxLowerY);
                designedPinned.add(nodeId);
            }
        }
        resolved = JunctionFeasibleElevationResolver.refine(
            network,
            naturalHeightsByNode,
            approachConstraints,
            resolved,
            designedPinned);
        java.util.Set<String> unanimousNodes = new java.util.HashSet<>();
        for (Map.Entry<String, List<Integer>> e : naturalHeightsByNode.entrySet()) {
            List<Integer> vals = e.getValue();
            if (vals != null && !vals.isEmpty()) {
                int first = vals.getFirst();
                boolean same = true;
                for (int i = 1; i < vals.size(); i++) {
                    if (vals.get(i) != first) {
                        same = false;
                        break;
                    }
                }
                if (same) {
                    unanimousNodes.add(e.getKey());
                }
            }
        }
        cancel.throwIfCancelled();
        lastPass2FastPathHits = 0;
        Map<String, List<Integer>> pinnedNaturalHeights = allowPass2FastPath
            ? collectNaturalHeights(network, terrain, resolved, pass1Memo, unanimousNodes, cancel)
            : collectNaturalHeights(network, terrain, resolved, null, null, cancel);
        cancel.throwIfCancelled();
        designed.targets().forEach((id, y) -> pinnedNaturalHeights.put(id, List.of(y)));
        autoUnderpassCaps.forEach((id, y) -> pinnedNaturalHeights.put(id, List.of(y)));
        Map<String, Integer> refined = JunctionFeasibleElevationResolver.refine(
            network,
            pinnedNaturalHeights,
            approachConstraints,
            resolved,
            designedPinned);
        cancel.throwIfCancelled();
        List<AutomaticNodeElevationContinuity.GradeSeparatedBoundaryAnchor> gsAnchors =
            collectGradeSeparatedBoundaryAnchors(network, terrain, refined, hardConflicts, cancel);
        Map<String, Integer> projected =
            AutomaticNodeElevationContinuity.project(network, approachConstraints, refined, gsAnchors);
        return new NetworkNodeElevationResult(projected, hardConflicts, hardConflictSamples);
    }

    private List<AutomaticNodeElevationContinuity.GradeSeparatedBoundaryAnchor>
            collectGradeSeparatedBoundaryAnchors(
                    RoadNetwork network,
                    TerrainSampler terrain,
                    Map<String, Integer> heights,
                    java.util.Set<String> hardConflicts,
                    RoadPreviewCancellationToken cancel) {
        List<AutomaticNodeElevationContinuity.GradeSeparatedBoundaryAnchor> anchors = new ArrayList<>();
        if (network == null || terrain == null || heights == null || heights.isEmpty()) {
            return anchors;
        }
        var config = context.roadConfig();
        var naturalRoadHeight = nodeTargetHeights.naturalRoadHeightAtNode();
        var naturalEdgeHeight = nodeTargetHeights.naturalEdgeHeightAtNode();
        for (RoadEdge edge : network.getEdges().values()) {
            cancel.throwIfCancelled();
            RoadNode startNode = network.getNode(edge.getStartNodeId());
            RoadNode endNode = network.getNode(edge.getEndNodeId());
            if (startNode == null || endNode == null) {
                continue;
            }
            double lengthBlocks = context.edgeLengthBlocks(network, edge);
            if (lengthBlocks <= 0.0) {
                continue;
            }
            float maxSlope = RoadModelUtils.getEffectiveMaxSlope(network, edge, config);
            int maxRise = Math.max(0, (int) Math.floor(lengthBlocks * maxSlope / 100.0 + 1e-9));
            addGsBoundaryAnchorIfApplicable(
                anchors, startNode, endNode, edge, maxRise,
                network, terrain, heights, hardConflicts, naturalRoadHeight, naturalEdgeHeight);
            addGsBoundaryAnchorIfApplicable(
                anchors, endNode, startNode, edge, maxRise,
                network, terrain, heights, hardConflicts, naturalRoadHeight, naturalEdgeHeight);
        }
        return anchors;
    }

    private void addGsBoundaryAnchorIfApplicable(
            List<AutomaticNodeElevationContinuity.GradeSeparatedBoundaryAnchor> anchors,
            RoadNode gsNode,
            RoadNode otherNode,
            RoadEdge edge,
            int maxRise,
            RoadNetwork network,
            TerrainSampler terrain,
            Map<String, Integer> heights,
            java.util.Set<String> hardConflicts,
            GradeSeparationPolicy.NaturalRoadHeightAtNode naturalRoadHeight,
            GradeSeparationPolicy.NaturalEdgeHeightAtNode naturalEdgeHeight) {
        if (!gsNode.isGradeSeparated() && !gsNode.isStackGradeSeparated()) {
            return;
        }
        if (otherNode.isGradeSeparated() || otherNode.isStackGradeSeparated()) {
            return;
        }
        if ((hardConflicts != null
                && (hardConflicts.contains(gsNode.getId()) || hardConflicts.contains(otherNode.getId())))
                || !heights.containsKey(otherNode.getId())) {
            return;
        }
        Integer underpassY = heights.get(gsNode.getId());
        Integer forced = gradeSeparation.resolveForcedEndpointHeight(
            gsNode, network, edge, terrain, true, naturalRoadHeight, naturalEdgeHeight, underpassY);
        Integer anchorY = forced != null ? forced : underpassY;
        if (anchorY != null) {
            anchors.add(new AutomaticNodeElevationContinuity.GradeSeparatedBoundaryAnchor(
                otherNode.getId(), anchorY, maxRise));
        }
    }

    private record DesignedElevationConsensus(
            Map<String, Integer> targets,
            java.util.Set<String> conflicts,
            Map<String, List<Integer>> conflictSamples) {
    }

    /** A saved design is a constraint; an AUTO terrain estimate is only a preference. */
    private DesignedElevationConsensus collectDesignedTargets(
            RoadNetwork network,
            TerrainSampler terrain,
            RoadPreviewCancellationToken cancel) {
        Map<String, List<Integer>> samples = new LinkedHashMap<>();
        for (RoadEdge edge : network.getEdges().values()) {
            cancel.throwIfCancelled();
            for (String id : List.of(edge.getStartNodeId(), edge.getEndNodeId())) {
                RoadNode node = network.getNode(id);
                if (node == null || gradeSeparation.shouldExcludeElevatedRoadFromNaturalConsensus(
                        node, edge, network, terrain, nodeTargetHeights.naturalRoadHeightAtNode())) continue;
                var height = VerticalAlignmentEndpointHeight.atNode(network, edge, node, context.roadConfig());
                if (height.isPresent()) samples.computeIfAbsent(id, ignored -> new ArrayList<>()).add(height.getAsInt());
            }
        }
        Map<String, Integer> targets = new LinkedHashMap<>();
        java.util.Set<String> conflicts = new java.util.LinkedHashSet<>();
        Map<String, List<Integer>> conflictSamples = new LinkedHashMap<>();
        samples.forEach((id, values) -> {
            if (values == null || values.isEmpty()) {
                return;
            }
            // Hard design constraints: integer elevations must agree exactly (not soft terrain spread).
            RoadSlopeUtils.JunctionHeightResolution resolution =
                RoadSlopeUtils.resolveJunctionHeight(values);
            if (resolution.spread() == 0) {
                targets.put(id, resolution.height());
            } else {
                conflicts.add(id);
                conflictSamples.put(id, List.copyOf(values));
            }
        });
        return new DesignedElevationConsensus(targets, conflicts, conflictSamples);
    }

    public int junctionTargetHeight(RoadNode node, RoadNetwork network, TerrainSampler terrain) {
        if (node == null || network == null || terrain == null) {
            return TerrainSampler.DEFAULT_SEA_LEVEL;
        }
        Map<String, Integer> resolved = resolve(network, terrain, null);
        Integer height = resolved.get(node.getId());
        return height != null ? height : context.groundHeightAtNode(terrain, node, network);
    }

    private record Pass1EdgeMemo(
            List<PathSegment> segments,
            OptionalInt startDesign,
            OptionalInt endDesign,
            boolean hasNaturalResult,
            int startY,
            int endY) {
    }

    private Map<String, List<Integer>> collectNaturalHeights(
            RoadNetwork network,
            TerrainSampler terrain,
            Map<String, Integer> junctionHeights,
            Map<String, Pass1EdgeMemo> pass1Memo,
            java.util.Set<String> unanimousPass1Nodes,
            RoadPreviewCancellationToken cancel) {
        Map<String, List<Integer>> naturalHeightsByNode = new LinkedHashMap<>();
        GradeSeparationPolicy.NaturalRoadHeightAtNode naturalRoadHeight =
            nodeTargetHeights.naturalRoadHeightAtNode();
        boolean isPass1 = junctionHeights.isEmpty();

        for (RoadEdge edge : network.getEdges().values()) {
            cancel.throwIfCancelled();
            RoadNode startNode = network.getNode(edge.getStartNodeId());
            RoadNode endNode = network.getNode(edge.getEndNodeId());
            if (startNode == null || endNode == null) {
                continue;
            }
            Pass1EdgeMemo memo = pass1Memo != null ? pass1Memo.get(edge.getId()) : null;
            List<PathSegment> segments = memo != null
                ? memo.segments()
                : context.samplePath(RoadPlanGeometry.resolveEdgeCenterline(network, edge));
            if (segments.isEmpty()) {
                continue;
            }
            OptionalInt startDesign = memo != null
                ? memo.startDesign()
                : VerticalAlignmentEndpointHeight.atNode(network, edge, startNode, context.roadConfig());
            OptionalInt endDesign = memo != null
                ? memo.endDesign()
                : VerticalAlignmentEndpointHeight.atNode(network, edge, endNode, context.roadConfig());
            if (startDesign.isPresent() && endDesign.isPresent()) {
                if (isPass1 && pass1Memo != null) {
                    pass1Memo.put(edge.getId(), new Pass1EdgeMemo(segments, startDesign, endDesign, false, 0, 0));
                }
                collectNaturalHeightSample(
                    naturalHeightsByNode, startNode, edge, startDesign.getAsInt(),
                    network, terrain, naturalRoadHeight);
                collectNaturalHeightSample(
                    naturalHeightsByNode, endNode, edge, endDesign.getAsInt(),
                    network, terrain, naturalRoadHeight);
                continue;
            }

            Integer pinnedStart = junctionHeights.get(startNode.getId());
            Integer pinnedEnd = junctionHeights.get(endNode.getId());
            // PGA01: Pass 2 fast-path — when both endpoints already had unanimous consensus in Pass 1
            // and the resolved junction heights match Pass 1 endpoints exactly, skip redundant profile solve.
            if (!isPass1 && memo != null && memo.hasNaturalResult()
                    && unanimousPass1Nodes != null
                    && unanimousPass1Nodes.contains(startNode.getId())
                    && unanimousPass1Nodes.contains(endNode.getId())
                    && pinnedStart != null && pinnedStart == memo.startY()
                    && pinnedEnd != null && pinnedEnd == memo.endY()
                    && !startNode.isGradeSeparated() && !endNode.isGradeSeparated()
                    && !startNode.isStackGradeSeparated() && !endNode.isStackGradeSeparated()) {
                lastPass2FastPathHits++;
                collectNaturalHeightSample(
                    naturalHeightsByNode, startNode, edge, memo.startY(),
                    network, terrain, naturalRoadHeight);
                collectNaturalHeightSample(
                    naturalHeightsByNode, endNode, edge, memo.endY(),
                    network, terrain, naturalRoadHeight);
                continue;
            }
            ProfileSolveResult profile;
            try {
                profile = context.solveEdgeProfile(
                    segments,
                    terrain,
                    network,
                    edge,
                    startNode,
                    endNode,
                    resolvePinnedEndpoint(
                        startNode, network, edge, terrain, false, naturalRoadHeight, pinnedStart),
                    resolvePinnedEndpoint(
                        endNode, network, edge, terrain, false, naturalRoadHeight, pinnedEnd));
            } catch (IllegalStateException ex) {
                // Confirmed VA + unreliable map: skip natural-height sampling; edge build will fail closed.
                continue;
            }
            List<SegmentHeightInfo> heightInfos = profile.heightInfos();
            if (heightInfos.isEmpty()) {
                continue;
            }
            int firstY = heightInfos.getFirst().targetStart;
            int lastY = heightInfos.getLast().targetEnd;
            if (isPass1 && pass1Memo != null) {
                pass1Memo.put(edge.getId(), new Pass1EdgeMemo(segments, startDesign, endDesign, true, firstY, lastY));
            }
            collectNaturalHeightSample(
                naturalHeightsByNode, startNode, edge, firstY,
                network, terrain, naturalRoadHeight);
            collectNaturalHeightSample(
                naturalHeightsByNode, endNode, edge, lastY,
                network, terrain, naturalRoadHeight);
        }
        return naturalHeightsByNode;
    }

    private Integer resolvePinnedEndpoint(
            RoadNode node,
            RoadNetwork network,
            RoadEdge edge,
            TerrainSampler terrain,
            boolean applyGradeSeparation,
            GradeSeparationPolicy.NaturalRoadHeightAtNode naturalRoadHeight,
            Integer pinnedJunctionHeight) {
        Integer forced = gradeSeparation.resolveForcedEndpointHeight(
            node,
            network,
            edge,
            terrain,
            applyGradeSeparation,
            naturalRoadHeight,
            nodeTargetHeights.naturalEdgeHeightAtNode());
        if (forced != null) {
            return forced;
        }
        return pinnedJunctionHeight;
    }

    private Map<String, List<JunctionFeasibleElevationResolver.ApproachConstraint>> collectApproachConstraints(
            RoadNetwork network,
            RoadPreviewCancellationToken cancel) {
        Map<String, List<JunctionFeasibleElevationResolver.ApproachConstraint>> constraints =
            new LinkedHashMap<>();
        if (network == null) {
            return constraints;
        }
        var config = context.roadConfig();
        for (RoadEdge edge : network.getEdges().values()) {
            cancel.throwIfCancelled();
            RoadNode startNode = network.getNode(edge.getStartNodeId());
            RoadNode endNode = network.getNode(edge.getEndNodeId());
            if (startNode == null || endNode == null) {
                continue;
            }
            double lengthBlocks = context.edgeLengthBlocks(network, edge);
            if (lengthBlocks <= 0.0) {
                continue;
            }
            float maxSlope = RoadModelUtils.getEffectiveMaxSlope(network, edge, config);
            addApproachConstraint(constraints, startNode.getId(), endNode.getId(), lengthBlocks, maxSlope);
            addApproachConstraint(constraints, endNode.getId(), startNode.getId(), lengthBlocks, maxSlope);
        }
        return constraints;
    }

    private static void addApproachConstraint(
            Map<String, List<JunctionFeasibleElevationResolver.ApproachConstraint>> constraints,
            String nodeId,
            String oppositeNodeId,
            double lengthBlocks,
            float maxSlope) {
        constraints
            .computeIfAbsent(nodeId, id -> new ArrayList<>())
            .add(new JunctionFeasibleElevationResolver.ApproachConstraint(
                oppositeNodeId,
                lengthBlocks,
                maxSlope));
    }

    private void collectNaturalHeightSample(
            Map<String, List<Integer>> naturalHeightsByNode,
            RoadNode node,
            RoadEdge edge,
            int naturalHeight,
            RoadNetwork network,
            TerrainSampler terrain,
            GradeSeparationPolicy.NaturalRoadHeightAtNode naturalRoadHeight) {
        if (node == null || edge == null) {
            return;
        }
        if (gradeSeparation.shouldExcludeElevatedRoadFromNaturalConsensus(
            node, edge, network, terrain, naturalRoadHeight)) {
            return;
        }
        naturalHeightsByNode
            .computeIfAbsent(node.getId(), id -> new ArrayList<>())
            .add(naturalHeight);
    }
}



