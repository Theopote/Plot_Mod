package com.plot.plugin.road.pipeline;

import com.plot.plugin.road.lamp.RoadLampPlacementPass;
import com.plot.plugin.road.pipeline.corridor.ColumnKey;

import com.plot.api.world.IBlockProjectionService;
import com.plot.api.world.ICoordinateService;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.JunctionBlocks;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.pipeline.construction.ConstructionDetection;
import com.plot.plugin.road.pipeline.marking.RoadRailConnectivityValidator;
import com.plot.plugin.road.pipeline.marking.RoadRailPlacementPass;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.solid.RoadVoxelRasterizer;

import java.util.Map;

/**
 * Merges edge/junction build output and applies pipeline metrics onto {@link RoadGenerationResult}.
 */
public final class RoadGenerationResultAssembler {
    private RoadGenerationResultAssembler() {
    }

    public static RoadGenerationResult aggregateNetwork(
            RoadNetwork network,
            Iterable<RoadGenerationResult> edgeResults,
            Map<String, JunctionBlocks> junctionResults,
            RoadGenerationPipelineHost host) {
        return aggregateNetwork(network, edgeResults, junctionResults, host, true);
    }

    /**
     * @param runFinalAcceptance false 时跳过合并内终态验收（预览 MERGE 用，由 VALIDATE 阶段权威执行）。
     */
    public static RoadGenerationResult aggregateNetwork(
            RoadNetwork network,
            Iterable<RoadGenerationResult> edgeResults,
            Map<String, JunctionBlocks> junctionResults,
            RoadGenerationPipelineHost host,
            boolean runFinalAcceptance) {
        return aggregateNetwork(
            network, edgeResults, junctionResults, host, runFinalAcceptance,
            com.plot.plugin.road.async.RoadPreviewCancellationToken.none());
    }

    /**
     * APB01 / APB06: 支持协作式取消检查点与隔离快照 {@link RoadGenerationPipelineHost} 的全网聚合入口。
     */
    public static RoadGenerationResult aggregateNetwork(
            RoadNetwork network,
            Iterable<RoadGenerationResult> edgeResults,
            Map<String, JunctionBlocks> junctionResults,
            RoadGenerationPipelineHost host,
            boolean runFinalAcceptance,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken) {
        var cancel = cancellationToken != null
            ? cancellationToken
            : com.plot.plugin.road.async.RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();
        RoadGenerationResult aggregate = new RoadGenerationResult(0);
        if (network != null) {
            aggregate.sameTopologyScope = (pos, edgeA, edgeB) ->
                sharesSameGradeTopology(network, junctionResults, host, pos, edgeA, edgeB);
        }
        long t0 = System.nanoTime();
        if (edgeResults != null) {
            int mergedEdges = 0;
            for (RoadGenerationResult edgeResult : edgeResults) {
                if ((++mergedEdges & 0x3F) == 0) {
                    cancel.throwIfCancelled();
                }
                mergeResult(aggregate, edgeResult);
            }
        }
        cancel.throwIfCancelled();
        long t1 = System.nanoTime();
        RoadEdgeStageProfiler.record("agg_01_merge_edges", t0);
        if (network != null && junctionResults != null && host != null) {
            int mergedJunctions = 0;
            for (Map.Entry<String, JunctionBlocks> entry : junctionResults.entrySet()) {
                if ((++mergedJunctions & 0x07) == 0) {
                    cancel.throwIfCancelled();
                }
                mergeJunctionForNode(aggregate, network.getNode(entry.getKey()), entry.getValue(), network, host);
            }
        }
        cancel.throwIfCancelled();
        long t2 = System.nanoTime();
        RoadEdgeStageProfiler.record("agg_02_merge_junctions", t1);
        // 合并前一次规划重叠列设计 Y；接缝只消费，不再内嵌裁决。
        var columnPlan = com.plot.plugin.road.pipeline.corridor.ColumnDesignElevationPlanner.plan(
            junctionResults, network);
        long tColPlan = System.nanoTime();
        RoadEdgeStageProfiler.record("agg_03_column_plan", t2);
        cancel.throwIfCancelled();
        com.plot.plugin.road.pipeline.corridor.JunctionSeamReconciliationPass.apply(
            aggregate, junctionResults, columnPlan);
        long tSeam = System.nanoTime();
        RoadEdgeStageProfiler.record("agg_04_seam_reconcile", tColPlan);
        cancel.throwIfCancelled();
        com.plot.plugin.road.pipeline.corridor.RoadSurfacePlacementPass.clearIntrudingFill(aggregate);
        long tClear = System.nanoTime();
        RoadEdgeStageProfiler.record("agg_05_clear_intruding_fill", tSeam);
        cancel.throwIfCancelled();
        com.plot.plugin.road.pipeline.corridor.UnderpassPavementSealPass.apply(aggregate);
        reconcileGradeSeparatedOverpassDeckExpectations(aggregate, network, junctionResults);
        long tSeal = System.nanoTime();
        RoadEdgeStageProfiler.record("agg_06_underpass_seal", tClear);
        cancel.throwIfCancelled();
        // Shape pass first; connectivity after lamps so reports reflect final aggregate (FV05).
        RoadRailPlacementPass.apply(aggregate);
        long tRailPlace = System.nanoTime();
        RoadEdgeStageProfiler.record("agg_07_rail_placement", tSeal);
        cancel.throwIfCancelled();
        if (!aggregate.roadLampCandidates.isEmpty() && host != null) {
            var junctionColumns = new java.util.HashSet<ColumnKey>();
            if (junctionResults != null) {
                for (var junction : junctionResults.values()) {
                    var context = junction.constructionContext();
                    junctionColumns.addAll(context.footprint().clearance());
                    junctionColumns.addAll(context.protectedCavityColumns());
                    junctionColumns.addAll(context.approachCavityColumns());
                }
            }
            RoadLampPlacementPass.apply(aggregate, junctionColumns, host.projectionHandler()::getSetBlockArgumentAt);
        }
        long tLamp = System.nanoTime();
        RoadEdgeStageProfiler.record("agg_08_lamp_placement", tRailPlace);
        cancel.throwIfCancelled();
        // TFA03: sanitize tunnel lights whose mount was altered by junction/sealing passes.
        com.plot.plugin.road.pipeline.corridor.TunnelFinalVoxelValidator.sanitizeUnsupportedTunnelLights(aggregate);
        long tTunnelLight = System.nanoTime();
        RoadEdgeStageProfiler.record("agg_09_tunnel_light_sanitize", tLamp);
        cancel.throwIfCancelled();
        // 合并阶段只做候选 scrub；这里再全表收一次，保证用途表不变量。
        aggregate.scrubStaleClearancePurposes();
        long tScrub = System.nanoTime();
        RoadEdgeStageProfiler.record("agg_10_clearance_scrub", tTunnelLight);
        cancel.throwIfCancelled();
        RoadRailConnectivityValidator.validate(aggregate);
        long tRailConn = System.nanoTime();
        RoadEdgeStageProfiler.record("agg_11_rail_connectivity", tScrub);
        long acceptanceNanos = 0L;
        if (runFinalAcceptance) {
            cancel.throwIfCancelled();
            // 边级完整性指标在 mergeFrom 后已滞后；用设计期望对照最终方块覆盖严重计数。
            long tAcc0 = System.nanoTime();
            com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator.applyToAggregate(aggregate);
            acceptanceNanos = System.nanoTime() - tAcc0;
            RoadEdgeStageProfiler.record("agg_12_final_acceptance", tAcc0);
        }
        aggregate.assembleMergeEdgesNanos = t1 - t0;
        aggregate.assembleMergeJunctionsNanos = t2 - t1;
        aggregate.assembleSeamNanos = tSeam - t2;
        aggregate.assembleClearIntrudingFillNanos = tClear - tSeam;
        aggregate.assembleUnderpassSealNanos = tSeal - tClear;
        aggregate.assembleRailPassNanos = (tRailPlace - tSeal) + (tRailConn - tScrub);
        aggregate.assembleLampPassNanos = tLamp - tRailPlace;
        aggregate.assembleTunnelLightSanitizeNanos = tTunnelLight - tLamp;
        aggregate.assembleClearanceScrubNanos = tScrub - tTunnelLight;
        aggregate.assembleAcceptanceNanos = acceptanceNanos;
        return aggregate;
    }

    public static void mergeJunctionForNode(
            RoadGenerationResult target,
            RoadNode node,
            JunctionBlocks junction,
            RoadNetwork network,
            RoadGenerationPipelineHost host) {
        if (target == null || junction == null || host == null) {
            return;
        }
        RoadSystemConfig config = host.config();
        java.util.Set<String> participantEdgeIds = collectAtGradeParticipantEdgeIds(
            node, network, junction.resolvedElevatedRoadId());
        mergeJunction(
            target,
            junction,
            host.coordinateTransformer(),
            host.projectionHandler(),
            host.resolveBlockId(resolveJunctionMaterial(node, network, config, false)),
            host.resolveBlockId(resolveJunctionMaterial(node, network, config, true)),
            host.resolveBlockId(resolveJunctionMarkingMaterial(node, network, config)),
            participantEdgeIds);
    }

    private static java.util.Set<String> collectAtGradeParticipantEdgeIds(
            RoadNode node, RoadNetwork network, String resolvedElevatedRoadId) {
        if (node == null || network == null) {
            return java.util.Set.of();
        }
        java.util.Set<String> participants = new java.util.LinkedHashSet<>();
        for (String edgeId : node.getConnectedEdgeIds()) {
            RoadEdge edge = network.getEdge(edgeId);
            if (edge == null) {
                continue;
            }
            if ((node.isGradeSeparated() || node.isStackGradeSeparated())
                    && isElevatedJunctionEdge(node, edge, resolvedElevatedRoadId)) {
                continue;
            }
            participants.add(edgeId);
        }
        return participants;
    }

    public static void mergeResult(RoadGenerationResult target, RoadGenerationResult source) {
        if (target != null) {
            target.mergeFrom(source);
        }
    }

    public static void mergeJunction(
            RoadGenerationResult target,
            JunctionBlocks junction,
            ICoordinateService coordinateTransformer,
            IBlockProjectionService projectionHandler,
            String roadBlockId,
            String sidewalkBlockId,
            String markingBlockId) {
        mergeJunction(target, junction, coordinateTransformer, projectionHandler,
            roadBlockId, sidewalkBlockId, markingBlockId, java.util.Set.of());
    }

    public static void mergeJunction(
            RoadGenerationResult target,
            JunctionBlocks junction,
            ICoordinateService coordinateTransformer,
            IBlockProjectionService projectionHandler,
            String roadBlockId,
            String sidewalkBlockId,
            String markingBlockId,
            java.util.Set<String> participantEdgeIds) {
        if (target == null || junction == null) {
            return;
        }
        java.util.Set<net.minecraft.util.math.BlockPos> protectedBlocks =
            junction.validationManifest() != null
                ? new java.util.HashSet<>(junction.validationManifest().expectedProtectedBlocks())
                : java.util.Set.of();
        RoadVoxelRasterizer.flushJunctionSolids(
            target,
            junction.getSolids(),
            coordinateTransformer,
            projectionHandler,
            roadBlockId,
            sidewalkBlockId,
            markingBlockId,
            protectedBlocks,
            participantEdgeIds);
        if (!junction.getElevatedSolids().isEmpty()) {
            RoadVoxelRasterizer.flushJunctionSolids(
                target,
                junction.getElevatedSolids(),
                coordinateTransformer,
                projectionHandler,
                roadBlockId,
                sidewalkBlockId,
                markingBlockId,
                java.util.Set.of(),
                junction.elevatedParticipantEdgeIds());
        }
    }

    public static void mergeJunctionBlocks(
            RoadGenerationResult target,
            JunctionBlocks junction,
            RoadGenerationPipelineHost host,
            String roadMaterial,
            String sidewalkMaterial) {
        if (host == null) {
            return;
        }
        mergeJunction(
            target,
            junction,
            host.coordinateTransformer(),
            host.projectionHandler(),
            host.resolveBlockId(roadMaterial),
            host.resolveBlockId(sidewalkMaterial),
            null);
    }

    public static String resolveJunctionMaterial(
            RoadNode node,
            RoadNetwork network,
            RoadSystemConfig config,
            boolean sidewalk) {
        if (sidewalk) {
            return com.plot.plugin.road.pipeline.corridor.JunctionMaterialPolicy
                .resolveSidewalkMaterial(node, network, config);
        }
        return com.plot.plugin.road.pipeline.corridor.JunctionMaterialPolicy
            .resolveCarriagewayMaterial(node, network, config);
    }

    public static String resolveJunctionMarkingMaterial(
            RoadNode node,
            RoadNetwork network,
            RoadSystemConfig config) {
        return com.plot.plugin.road.pipeline.corridor.JunctionMaterialPolicy
            .resolveMarkingMaterial(node, network, config);
    }

    /**
     * @param resolvedElevatedRoadId 生成前已解析的上层道路（含 AUTO 判定结果）；
     *     为 null 时回退到 {@link RoadNode#getElevatedRoadId()}。
     */
    public static boolean isElevatedJunctionEdge(
            RoadNode node,
            RoadEdge edge,
            String resolvedElevatedRoadId) {
        if (node == null || edge == null) {
            return false;
        }
        if (node.isStackGradeSeparated() && node.isStackUpperEdge(edge.getId())) {
            return true;
        }
        String elevatedRoadId = resolvedElevatedRoadId != null && !resolvedElevatedRoadId.isBlank()
            ? resolvedElevatedRoadId
            : node.getElevatedRoadId();
        return elevatedRoadId != null && elevatedRoadId.equals(edge.getRoadId());
    }

    public static void applyBuildMetrics(RoadGenerationResult result, RoadEdgeBuildMetrics metrics) {
        result.cutVolume = metrics.cutVolume;
        result.fillVolume = metrics.fillVolume;
        result.bridgeCount = metrics.bridgeCount;
        result.tunnelCount = metrics.tunnelCount;
        result.portalFoundCount = metrics.portalFoundCount;
        result.portalNotFoundCount = metrics.portalNotFoundCount;
    }

    public static void applyConstructionStats(RoadGenerationResult result, ConstructionDetection detection) {
        result.constructionTypes.addAll(detection.constructionTypes());
        for (int i = 0; i < detection.constructionTypes().size(); i++) {
            double distance = detection.segmentDistances().get(i);
            switch (detection.constructionTypes().get(i)) {
                case BRIDGE, BRIDGE_ABUTMENT -> result.bridgeLength += distance;
                case TUNNEL, TUNNEL_PORTAL -> result.tunnelLength += distance;
                case ROAD, CUT, FILL -> result.normalRoadLength += distance;
            }
        }
        result.profileConstructionRuns.clear();
        if (detection.runs() == null) {
            return;
        }
        for (var run : detection.runs()) {
            if (run.type() == com.plot.plugin.road.RoadConstructionType.BRIDGE
                    || run.type() == com.plot.plugin.road.RoadConstructionType.TUNNEL) {
                result.profileConstructionRuns.add(new com.plot.plugin.road.profile.ConstructionRunChartMarker(
                    run.startStation(), run.endStation(), run.type()));
            }
        }
    }

    /**
     * TFC02: returns true when two edges belong to the same road, or meet at a shared
     * at-grade junction node AND {@code pos} lies within that junction's actual construction
     * footprint / envelope (reusing {@code JunctionConstructionContext} instead of a loose circle).
     */
    private static boolean sharesSameGradeTopology(
            RoadNetwork network,
            Map<String, JunctionBlocks> junctionResults,
            RoadGenerationPipelineHost host,
            net.minecraft.util.math.BlockPos pos,
            String edgeIdA,
            String edgeIdB) {
        if (edgeIdA == null || edgeIdB == null) {
            return false;
        }
        if (edgeIdA.equals(edgeIdB)) {
            return true;
        }
        RoadEdge a = network.getEdge(edgeIdA);
        RoadEdge b = network.getEdge(edgeIdB);
        if (a == null || b == null) {
            return false;
        }
        String sharedNodeId = null;
        if (a.getStartNodeId().equals(b.getStartNodeId()) || a.getStartNodeId().equals(b.getEndNodeId())) {
            sharedNodeId = a.getStartNodeId();
        } else if (a.getEndNodeId().equals(b.getStartNodeId()) || a.getEndNodeId().equals(b.getEndNodeId())) {
            sharedNodeId = a.getEndNodeId();
        }
        if (sharedNodeId == null) {
            return false;
        }
        RoadNode sharedNode = network.getNode(sharedNodeId);
        if (sharedNode == null) {
            return true;
        }
        // TFB02/TFC02/PHB02: AUTO or explicit grade-separated node separates upper and lower roads.
        JunctionBlocks junction = junctionResults != null ? junctionResults.get(sharedNodeId) : null;
        if (sharedNode.isGradeSeparated() || sharedNode.isStackGradeSeparated()) {
            String resolvedElevated = junction != null && junction.resolvedElevatedRoadId() != null
                    && !junction.resolvedElevatedRoadId().isBlank()
                ? junction.resolvedElevatedRoadId()
                : sharedNode.getElevatedRoadId();
            if (sharedNode.isGradeSeparated()
                    && (resolvedElevated == null || resolvedElevated.isBlank())) {
                return false;
            }
            boolean aUpper = isElevatedJunctionEdge(sharedNode, a, resolvedElevated);
            boolean bUpper = isElevatedJunctionEdge(sharedNode, b, resolvedElevated);
            if (aUpper != bUpper) {
                return false;
            }
        }
        // 同一条道路在同层节点处的相邻续接边（含洞口/切分过渡带）属于同一走廊拓扑，
        // 不受路口 2 格包络半径截断，避免同路开敞净空与隧道衬砌交界误报 missingLining。
        if (a.getRoadId() != null && a.getRoadId().equals(b.getRoadId())) {
            return true;
        }
        if (pos == null) {
            return true;
        }
        // TFC02: prefer actual JunctionConstructionContext footprint over approximate radius.
        if (junction != null && junction.constructionContext() != null) {
            var ctx = junction.constructionContext();
            var fp = ctx.footprint();
            if (!fp.paveColumns().isEmpty() || !fp.clearance().isEmpty()
                    || !ctx.protectedCavityColumns().isEmpty() || !ctx.approachCavityColumns().isEmpty()) {
                return isWithinJunctionEnvelope(pos, fp, ctx);
            }
        }
        // Fallback when no JunctionBlocks footprint exists: tight plaza radius (no wide 20+ circle).
        if (sharedNode.getPosition() != null && host != null && host.coordinateTransformer() != null) {
            net.minecraft.util.math.BlockPos nodeWorld = RoadVoxelRasterizer.toBlockPos(
                sharedNode.getPosition(), pos.getY(), host.coordinateTransformer());
            double dx = pos.getX() - nodeWorld.getX();
            double dz = pos.getZ() - nodeWorld.getZ();
            double tightRadius = sharedNode.getEffectivePlazaRadius(
                com.plot.plugin.road.RoadJunctionGeometry.DEFAULT_JUNCTION_RADIUS) + 2.0;
            return dx * dx + dz * dz <= tightRadius * tightRadius;
        }
        return true;
    }

    private static boolean isWithinJunctionEnvelope(
            net.minecraft.util.math.BlockPos pos,
            com.plot.plugin.road.pipeline.corridor.JunctionWorldFootprint footprint,
            com.plot.plugin.road.pipeline.corridor.JunctionConstructionContext ctx) {
        for (int dx = -6; dx <= 6; dx++) {
            for (int dz = -6; dz <= 6; dz++) {
                ColumnKey probe = new ColumnKey(pos.getX() + dx, pos.getZ() + dz);
                if (footprint.paveColumns().contains(probe)
                        || footprint.clearance().contains(probe)
                        || ctx.protectedCavityColumns().contains(probe)
                        || ctx.approachCavityColumns().contains(probe)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 立交交叉区斜坡上跨桥面/承重底板（BRIDGE/ROAD/MARKING）在保证下穿至少保留 2 格可通行净高
     * （{@code y >= underpassY + 3}）的前提下，若因纵坡略低于节点标高而压到下穿隧道的洞腔或顶衬期望，
     * 撤销该格的下穿隧道期望，避免终态验收把合法斜坡桥面板误报为 unclearedCavity / missingLining。
     * <p>
     * 严格约束：
     * <ul>
     *   <li>仅作用于显式或自动判定的立交节点（{@code isGradeSeparated || isStackGradeSeparated}）</li>
     *   <li>仅当该格全部隧道期望归属均来自本立交下穿边，且胜出方块属于本立交上跨边结构面层或其桥底承重层</li>
     *   <li>过低桥面（{@code y < underpassY + 3}）与非立交无关道路碰撞一律不放行</li>
     * </ul>
     */
    public static void reconcileGradeSeparatedOverpassDeckExpectations(
            RoadGenerationResult aggregate,
            RoadNetwork network,
            Map<String, JunctionBlocks> junctionResults) {
        if (aggregate == null || network == null || junctionResults == null || junctionResults.isEmpty()) {
            return;
        }
        if ((aggregate.expectedTunnelCavity == null || aggregate.expectedTunnelCavity.isEmpty())
                && (aggregate.expectedTunnelLining == null || aggregate.expectedTunnelLining.isEmpty())) {
            return;
        }
        for (Map.Entry<String, JunctionBlocks> entry : junctionResults.entrySet()) {
            RoadNode node = network.getNode(entry.getKey());
            JunctionBlocks junction = entry.getValue();
            if (node == null || junction == null || junction.validationManifest() == null) {
                continue;
            }
            if (!node.isGradeSeparated() && !node.isStackGradeSeparated()) {
                // 锐角平交路口外侧：两路离开平交口后若纵向分岔至垂直净高 ≥3 格（例如一上桥一下隧），
                // 允许上侧道路实体桥面/路面合法覆盖下侧隧道顶腔/衬砌期望（无关道路仍严格禁止）。
                reconcileDivergingAtGradeOverpass(aggregate, network, node, junction);
                continue;
            }
            String resolvedElevated = junction.resolvedElevatedRoadId() != null
                    && !junction.resolvedElevatedRoadId().isBlank()
                ? junction.resolvedElevatedRoadId()
                : node.getElevatedRoadId();
            if (node.isGradeSeparated() && (resolvedElevated == null || resolvedElevated.isBlank())) {
                continue;
            }
            java.util.Set<String> lowerEdgeIds = new java.util.HashSet<>();
            java.util.Set<String> upperEdgeIds = new java.util.HashSet<>();
            java.util.Set<String> lowerRoadIds = new java.util.HashSet<>();
            for (String edgeId : node.getConnectedEdgeIds()) {
                RoadEdge edge = network.getEdge(edgeId);
                if (edge == null) {
                    continue;
                }
                if (isElevatedJunctionEdge(node, edge, resolvedElevated)) {
                    upperEdgeIds.add(edgeId);
                } else {
                    lowerEdgeIds.add(edgeId);
                    if (edge.getRoadId() != null && !edge.getRoadId().isBlank()) {
                        lowerRoadIds.add(edge.getRoadId());
                    }
                }
            }
            // 两路立交（非自交）时，将同一上跨/下穿道路的其余边也纳入配对范围，
            // 覆盖斜交立交在相邻分段/节点外侧的桥隧上下重叠带（仍受局部 localUnderpassY + 3 净空约束）。
            if (node.isGradeSeparated() && !node.isStackGradeSeparated()
                    && resolvedElevated != null && !resolvedElevated.isBlank()) {
                for (RoadEdge edge : network.getEdges().values()) {
                    if (edge == null || edge.getRoadId() == null) {
                        continue;
                    }
                    if (resolvedElevated.equals(edge.getRoadId())) {
                        upperEdgeIds.add(edge.getId());
                    } else if (lowerRoadIds.contains(edge.getRoadId())) {
                        lowerEdgeIds.add(edge.getId());
                    }
                }
            }
            if (lowerEdgeIds.isEmpty() || upperEdgeIds.isEmpty()) {
                continue;
            }
            int junctionY = junction.validationManifest().junctionY();
            Map<ColumnKey, Integer> lowerSurfaceYByColumn = buildLowerSurfaceYByColumn(
                aggregate, lowerEdgeIds);
            Map<ColumnKey, Integer> upperSurfaceYByColumn = buildLowerSurfaceYByColumn(
                aggregate, upperEdgeIds);
            reconcileOverpassDeckSet(
                aggregate, aggregate.expectedTunnelCavity, aggregate.expectedTunnelCavityOwners,
                lowerEdgeIds, upperEdgeIds, resolvedElevated, junctionY, lowerSurfaceYByColumn, junction, false);
            reconcileOverpassDeckSet(
                aggregate, aggregate.expectedTunnelLining, aggregate.expectedTunnelLiningOwners,
                lowerEdgeIds, upperEdgeIds, resolvedElevated, junctionY, lowerSurfaceYByColumn, junction, true);
            reconcileUpperUnderdeckLiningCutByLowerTunnel(
                aggregate, lowerEdgeIds, upperEdgeIds, lowerSurfaceYByColumn, upperSurfaceYByColumn);
            // 起伏山地多立交路网中，远离交点处上下层相对高程可能反转；对称检查另一方向（仍严格受 localUpperY 垂向分离守卫约束）。
            reconcileUpperUnderdeckLiningCutByLowerTunnel(
                aggregate, upperEdgeIds, lowerEdgeIds, upperSurfaceYByColumn, lowerSurfaceYByColumn);
        }
    }

    /**
     * 锐角平交路口外侧纵向分岔对账：共享同一平交节点的两条不同道路在远离路口后若垂直拉开 ≥3 格，
     * 较高道路的路面/桥面/路基合法覆盖较低隧道的洞腔/衬砌期望；净高不足 3 格或无关道路一律不放行。
     */
    private static void reconcileDivergingAtGradeOverpass(
            RoadGenerationResult aggregate,
            RoadNetwork network,
            RoadNode node,
            JunctionBlocks junction) {
        Map<String, java.util.Set<String>> edgesByRoad = new java.util.LinkedHashMap<>();
        for (String edgeId : node.getConnectedEdgeIds()) {
            RoadEdge edge = network.getEdge(edgeId);
            if (edge == null || edge.getRoadId() == null || edge.getRoadId().isBlank()) {
                continue;
            }
            edgesByRoad.computeIfAbsent(edge.getRoadId(), ignored -> new java.util.HashSet<>()).add(edgeId);
        }
        if (edgesByRoad.size() < 2) {
            return;
        }
        int junctionY = junction.validationManifest().junctionY();
        for (var lowerEntry : edgesByRoad.entrySet()) {
            java.util.Set<String> lowerEdges = lowerEntry.getValue();
            java.util.Set<String> otherEdges = new java.util.HashSet<>();
            for (var other : edgesByRoad.entrySet()) {
                if (!other.getKey().equals(lowerEntry.getKey())) {
                    otherEdges.addAll(other.getValue());
                }
            }
            if (otherEdges.isEmpty()) {
                continue;
            }
            Map<ColumnKey, Integer> lowerSurfaceYByColumn = buildLowerSurfaceYByColumn(aggregate, lowerEdges);
            reconcileOverpassDeckSet(
                aggregate, aggregate.expectedTunnelCavity, aggregate.expectedTunnelCavityOwners,
                lowerEdges, otherEdges, null, junctionY, lowerSurfaceYByColumn, junction, false);
            reconcileOverpassDeckSet(
                aggregate, aggregate.expectedTunnelLining, aggregate.expectedTunnelLiningOwners,
                lowerEdges, otherEdges, null, junctionY, lowerSurfaceYByColumn, junction, true);
        }
    }

    /**
     * 立交上跨边若在交叉带边缘存在明洞/半隧道托底板（位于上跨路面下方 1~2 格），
     * 被下穿隧道自身洞腔（TUNNEL_INTERIOR）合法切穿时撤销该托底板衬砌期望。
     */
    private static void reconcileUpperUnderdeckLiningCutByLowerTunnel(
            RoadGenerationResult aggregate,
            java.util.Set<String> lowerEdgeIds,
            java.util.Set<String> upperEdgeIds,
            Map<ColumnKey, Integer> lowerSurfaceYByColumn,
            Map<ColumnKey, Integer> upperSurfaceYByColumn) {
        if (aggregate.expectedTunnelLining == null || aggregate.expectedTunnelLining.isEmpty()
                || aggregate.expectedTunnelCavityOwners == null) {
            return;
        }
        java.util.List<net.minecraft.util.math.BlockPos> toRevoke = null;
        for (net.minecraft.util.math.BlockPos pos : aggregate.expectedTunnelLining) {
            if (pos == null) {
                continue;
            }
            var liningOwners = aggregate.expectedTunnelLiningOwners != null
                ? aggregate.expectedTunnelLiningOwners.get(pos) : null;
            if (liningOwners == null || liningOwners.isEmpty()) {
                continue;
            }
            boolean hasUpper = false;
            boolean allKnown = true;
            for (String owner : liningOwners) {
                if (upperEdgeIds.contains(owner)) {
                    hasUpper = true;
                } else if (!lowerEdgeIds.contains(owner)) {
                    allKnown = false;
                    break;
                }
            }
            if (!hasUpper || !allKnown) {
                continue;
            }
            int localLowerY = resolveLocalUnderpassY(pos, Integer.MIN_VALUE, lowerSurfaceYByColumn);
            int localUpperY = resolveLocalUnderpassY(pos, Integer.MIN_VALUE, upperSurfaceYByColumn);
            if (localLowerY != Integer.MIN_VALUE && localUpperY != Integer.MIN_VALUE) {
                boolean strictlyUnderDeck = pos.getY() < localUpperY && pos.getY() > localLowerY;
                int minSeparation = strictlyUnderDeck ? 2 : 3;
                if (localUpperY < localLowerY + minSeparation) {
                    continue;
                }
            }
            var record = aggregate.placementRecords.get(pos);
            if (record == null || record.newBlockId == null) {
                continue;
            }
            boolean isAir = "minecraft:air".equals(record.newBlockId);
            boolean isTunnelDecorative = aggregate.placementLayers.get(pos)
                    == com.plot.plugin.road.solid.RoadSolidLayer.TUNNEL
                && aggregate.placementMaterialPriorities.get(pos) != null
                && aggregate.placementMaterialPriorities.get(pos)
                    >= com.plot.plugin.road.solid.RoadSolidMaterialPriority.DECORATIVE;
            if (!isAir && !isTunnelDecorative) {
                continue;
            }
            var purpose = aggregate.placementClearancePurposes.get(pos);
            boolean gradeSepAir = isAir
                && purpose == com.plot.plugin.road.pipeline.corridor.ClearancePurpose.GRADE_SEPARATION;
            boolean lowerTunnelCavity = false;
            if (aggregate.expectedTunnelCavityOwners != null) {
                var cavityOwners = aggregate.expectedTunnelCavityOwners.get(pos);
                if (cavityOwners != null) {
                    for (String owner : cavityOwners) {
                        if (lowerEdgeIds.contains(owner)) {
                            lowerTunnelCavity = true;
                            break;
                        }
                    }
                }
            }
            boolean lowerRoadHeadroom = false;
            if (isAir && purpose == com.plot.plugin.road.pipeline.corridor.ClearancePurpose.ROAD_HEADROOM) {
                for (int dy = 0; dy <= 24 && !lowerRoadHeadroom; dy++) {
                    for (int dx = -6; dx <= 6 && !lowerRoadHeadroom; dx++) {
                        for (int dz = -6; dz <= 6; dz++) {
                            var below = aggregate.expectedRoadSurfaces.get(pos.add(dx, -dy, dz));
                            if (below != null && below.isStructuralSurface()
                                    && below.roadId() != null && lowerEdgeIds.contains(below.roadId())) {
                                lowerRoadHeadroom = true;
                                break;
                            }
                        }
                    }
                }
            }
            if (!gradeSepAir && !lowerTunnelCavity && !lowerRoadHeadroom) {
                continue;
            }
            if (toRevoke == null) {
                toRevoke = new java.util.ArrayList<>();
            }
            toRevoke.add(pos);
        }
        if (toRevoke != null) {
            for (net.minecraft.util.math.BlockPos pos : toRevoke) {
                aggregate.expectedTunnelLining.remove(pos);
                if (aggregate.expectedTunnelLiningOwners != null) {
                    aggregate.expectedTunnelLiningOwners.remove(pos);
                }
            }
        }
    }

    private static Map<ColumnKey, Integer> buildLowerSurfaceYByColumn(
            RoadGenerationResult aggregate,
            java.util.Set<String> lowerEdgeIds) {
        Map<ColumnKey, Integer> lowerY = new java.util.HashMap<>();
        if (aggregate.expectedRoadSurfaces == null || aggregate.expectedRoadSurfaces.isEmpty()) {
            return lowerY;
        }
        for (var e : aggregate.expectedRoadSurfaces.entrySet()) {
            var surface = e.getValue();
            if (surface == null || !surface.isStructuralSurface()
                    || surface.roadId() == null || !lowerEdgeIds.contains(surface.roadId())) {
                continue;
            }
            ColumnKey col = new ColumnKey(e.getKey().getX(), e.getKey().getZ());
            int y = e.getKey().getY();
            lowerY.merge(col, y, Math::max);
        }
        return lowerY;
    }

    private static int resolveLocalUnderpassY(
            net.minecraft.util.math.BlockPos pos,
            int fallbackJunctionY,
            Map<ColumnKey, Integer> lowerSurfaceYByColumn) {
        if (lowerSurfaceYByColumn == null || lowerSurfaceYByColumn.isEmpty()) {
            return fallbackJunctionY;
        }
        Integer exact = lowerSurfaceYByColumn.get(new ColumnKey(pos.getX(), pos.getZ()));
        if (exact != null) {
            return exact;
        }
        Integer best = null;
        int bestDistSq = Integer.MAX_VALUE;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                Integer candidate = lowerSurfaceYByColumn.get(new ColumnKey(pos.getX() + dx, pos.getZ() + dz));
                if (candidate == null) {
                    continue;
                }
                int distSq = dx * dx + dz * dz;
                if (distSq < bestDistSq || (distSq == bestDistSq && candidate > best)) {
                    bestDistSq = distSq;
                    best = candidate;
                }
            }
        }
        return best != null ? best : fallbackJunctionY;
    }

    private static void reconcileOverpassDeckSet(
            RoadGenerationResult aggregate,
            java.util.Set<net.minecraft.util.math.BlockPos> expectationSet,
            Map<net.minecraft.util.math.BlockPos, java.util.Set<String>> ownersMap,
            java.util.Set<String> lowerEdgeIds,
            java.util.Set<String> upperEdgeIds,
            String elevatedRoadId,
            int fallbackJunctionY,
            Map<ColumnKey, Integer> lowerSurfaceYByColumn,
            JunctionBlocks junction,
            boolean allowGradeSeparationAir) {
        if (expectationSet == null || expectationSet.isEmpty()) {
            return;
        }
        java.util.List<net.minecraft.util.math.BlockPos> toRevoke = null;
        for (net.minecraft.util.math.BlockPos pos : expectationSet) {
            if (pos == null) {
                continue;
            }
            java.util.Set<String> owners = ownersMap != null ? ownersMap.get(pos) : null;
            if (owners == null || owners.isEmpty()) {
                // 路口本体写入的下穿洞腔/衬砌可能无单边 owner，仅限本立交路口包络列内放行。
                if (!isWithinJunctionColumnEnvelope(pos, junction)) {
                    continue;
                }
            } else if (!allowGradeSeparationAir) {
                if (!lowerEdgeIds.containsAll(owners)) {
                    continue;
                }
            } else {
                boolean hasLower = false;
                boolean allKnown = true;
                for (String owner : owners) {
                    if (lowerEdgeIds.contains(owner)) {
                        hasLower = true;
                    } else if (!upperEdgeIds.contains(owner)) {
                        allKnown = false;
                        break;
                    }
                }
                if (!hasLower || !allKnown) {
                    continue;
                }
            }
            boolean winningGradeSepAir = allowGradeSeparationAir
                && isWinningGradeSeparatedOverpassAir(aggregate, pos, upperEdgeIds, elevatedRoadId);
            boolean winningBlock = !winningGradeSepAir
                && isWinningGradeSeparatedOverpassBlock(aggregate, pos, upperEdgeIds, elevatedRoadId);
            if (!winningGradeSepAir && !winningBlock) {
                continue;
            }
            int localUnderpassY = resolveLocalUnderpassY(pos, fallbackJunctionY, lowerSurfaceYByColumn);
            // 实体上跨桥面/路基严格要求 y >= localUnderpassY + 3（保证 ≥2 格通行净高）；
            // GRADE_SEPARATION 净空空气本身就是下穿净空，在 y >= localUnderpassY + 1 均合法。
            boolean isDirectGradeSepAir = winningGradeSepAir
                && aggregate.placementClearancePurposes.get(pos)
                    == com.plot.plugin.road.pipeline.corridor.ClearancePurpose.GRADE_SEPARATION;
            int minY = isDirectGradeSepAir ? localUnderpassY + 1 : localUnderpassY + 3;
            if (pos.getY() < minY) {
                continue;
            }
            if (toRevoke == null) {
                toRevoke = new java.util.ArrayList<>();
            }
            toRevoke.add(pos);
        }
        if (toRevoke != null) {
            for (net.minecraft.util.math.BlockPos pos : toRevoke) {
                expectationSet.remove(pos);
                if (ownersMap != null) {
                    ownersMap.remove(pos);
                }
            }
        }
    }

    private static boolean isWithinJunctionColumnEnvelope(
            net.minecraft.util.math.BlockPos pos,
            JunctionBlocks junction) {
        if (pos == null || junction == null || junction.constructionContext() == null) {
            return false;
        }
        var ctx = junction.constructionContext();
        var fp = ctx.footprint();
        ColumnKey col = new ColumnKey(pos.getX(), pos.getZ());
        return fp.paveColumns().contains(col)
            || fp.clearance().contains(col)
            || ctx.protectedCavityColumns().contains(col)
            || ctx.approachCavityColumns().contains(col);
    }

    private static boolean isWinningGradeSeparatedOverpassAir(
            RoadGenerationResult aggregate,
            net.minecraft.util.math.BlockPos pos,
            java.util.Set<String> upperEdgeIds,
            String elevatedRoadId) {
        var record = aggregate.placementRecords.get(pos);
        if (record == null || !"minecraft:air".equals(record.newBlockId)) {
            return false;
        }
        var purpose = aggregate.placementClearancePurposes.get(pos);
        if (purpose == com.plot.plugin.road.pipeline.corridor.ClearancePurpose.GRADE_SEPARATION) {
            return true;
        }
        if (purpose == com.plot.plugin.road.pipeline.corridor.ClearancePurpose.ROAD_HEADROOM
                || purpose == com.plot.plugin.road.pipeline.corridor.ClearancePurpose.TUNNEL_INTERIOR) {
            if (purpose == com.plot.plugin.road.pipeline.corridor.ClearancePurpose.TUNNEL_INTERIOR
                    && aggregate.expectedTunnelCavityOwners != null) {
                var cavityOwners = aggregate.expectedTunnelCavityOwners.get(pos);
                if (cavityOwners != null) {
                    for (String owner : cavityOwners) {
                        if (isOwnedByUpperRoad(owner, upperEdgeIds, elevatedRoadId)) {
                            return true;
                        }
                    }
                }
            }
            // 上跨道路自身的 ROAD_HEADROOM / TUNNEL_INTERIOR 净空（含路堑边坡/路肩外扩）在交叉区切掉下穿隧道顶衬延伸部分
            for (int dy = 1; dy <= 8; dy++) {
                var belowSurface = aggregate.expectedRoadSurfaces.get(pos.down(dy));
                if (belowSurface != null
                        && belowSurface.isStructuralSurface()
                        && isOwnedByUpperRoad(belowSurface.roadId(), upperEdgeIds, elevatedRoadId)) {
                    return true;
                }
            }
            if (purpose == com.plot.plugin.road.pipeline.corridor.ClearancePurpose.ROAD_HEADROOM) {
                for (int dy = 0; dy <= 8; dy++) {
                    for (int dx = -6; dx <= 6; dx++) {
                        for (int dz = -6; dz <= 6; dz++) {
                            if (dx == 0 && dz == 0 && dy >= 1) {
                                continue;
                            }
                            var belowSurface = aggregate.expectedRoadSurfaces.get(pos.add(dx, -dy, dz));
                            if (belowSurface != null
                                    && belowSurface.isStructuralSurface()
                                    && isOwnedByUpperRoad(belowSurface.roadId(), upperEdgeIds, elevatedRoadId)) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean isWinningGradeSeparatedOverpassBlock(
            RoadGenerationResult aggregate,
            net.minecraft.util.math.BlockPos pos,
            java.util.Set<String> upperEdgeIds,
            String elevatedRoadId) {
        var record = aggregate.placementRecords.get(pos);
        if (record == null || record.newBlockId == null || "minecraft:air".equals(record.newBlockId)) {
            return false;
        }
        var layer = aggregate.placementLayers.get(pos);
        if (layer == null) {
            return false;
        }
        // 1) 上跨边结构路面 / 标线（含路口广场参与边）
        var surfaceAt = aggregate.expectedRoadSurfaces.get(pos);
        if (surfaceAt != null
                && isSurfaceOwnedByUpperRoad(aggregate, pos, surfaceAt, upperEdgeIds, elevatedRoadId)
                && (layer == com.plot.plugin.road.solid.RoadSolidLayer.ROAD
                    || layer == com.plot.plugin.road.solid.RoadSolidLayer.SIDEWALK
                    || layer == com.plot.plugin.road.solid.RoadSolidLayer.SHOULDER
                    || layer == com.plot.plugin.road.solid.RoadSolidLayer.BIKE_LANE
                    || layer == com.plot.plugin.road.solid.RoadSolidLayer.MEDIAN
                    || layer == com.plot.plugin.road.solid.RoadSolidLayer.MARKING
                    || layer == com.plot.plugin.road.solid.RoadSolidLayer.BRIDGE)) {
            return true;
        }
        // 2) 上跨边桥面板/路基承重层（BRIDGE/SUBGRADE 正上方 1~3 格或路肩填方边坡邻域为上跨边结构路面）
        if (layer == com.plot.plugin.road.solid.RoadSolidLayer.BRIDGE
                || layer == com.plot.plugin.road.solid.RoadSolidLayer.SUBGRADE) {
            int maxDy = layer == com.plot.plugin.road.solid.RoadSolidLayer.SUBGRADE ? 3 : 2;
            for (int dy = 1; dy <= maxDy; dy++) {
                var abovePos = pos.up(dy);
                var aboveSurface = aggregate.expectedRoadSurfaces.get(abovePos);
                if (aboveSurface != null
                        && aboveSurface.isStructuralSurface()
                        && isSurfaceOwnedByUpperRoad(aggregate, abovePos, aboveSurface, upperEdgeIds, elevatedRoadId)) {
                    return true;
                }
            }
            if (layer == com.plot.plugin.road.solid.RoadSolidLayer.SUBGRADE) {
                for (int dy = 0; dy <= 6; dy++) {
                    for (int dx = -6; dx <= 6; dx++) {
                        for (int dz = -6; dz <= 6; dz++) {
                            if (dx == 0 && dz == 0 && dy >= 1 && dy <= 3) {
                                continue;
                            }
                            var neighborPos = pos.add(dx, dy, dz);
                            var neighborSurface = aggregate.expectedRoadSurfaces.get(neighborPos);
                            if (neighborSurface != null
                                    && neighborSurface.isStructuralSurface()
                                    && isSurfaceOwnedByUpperRoad(
                                        aggregate, neighborPos, neighborSurface, upperEdgeIds, elevatedRoadId)) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        // 3) 上跨隧道自身设计的嵌入式/顶棚灯带（TUNNEL + DECORATIVE，归属上跨边）合法替代交叠衬砌
        if (layer == com.plot.plugin.road.solid.RoadSolidLayer.TUNNEL
                && aggregate.placementMaterialPriorities.get(pos) != null
                && aggregate.placementMaterialPriorities.get(pos)
                    >= com.plot.plugin.road.solid.RoadSolidMaterialPriority.DECORATIVE) {
            var lightDesign = aggregate.embeddedTunnelLightDesigns != null
                ? aggregate.embeddedTunnelLightDesigns.get(pos) : null;
            if (lightDesign != null
                    && isOwnedByUpperRoad(lightDesign.ownerId(), upperEdgeIds, elevatedRoadId)) {
                return true;
            }
            var cavityOwners = aggregate.expectedTunnelCavityOwners != null
                ? aggregate.expectedTunnelCavityOwners.get(pos) : null;
            if (cavityOwners != null) {
                for (String owner : cavityOwners) {
                    if (isOwnedByUpperRoad(owner, upperEdgeIds, elevatedRoadId)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isSurfaceOwnedByUpperRoad(
            RoadGenerationResult aggregate,
            net.minecraft.util.math.BlockPos surfacePos,
            com.plot.plugin.road.pipeline.corridor.ExpectedRoadSurface surface,
            java.util.Set<String> upperEdgeIds,
            String elevatedRoadId) {
        if (surface == null) {
            return false;
        }
        if (isOwnedByUpperRoad(surface.roadId(), upperEdgeIds, elevatedRoadId)) {
            return true;
        }
        if ((surface.roadId() == null || surface.roadId().isBlank())
                && aggregate != null && surfacePos != null) {
            var participants = aggregate.junctionPlazaParticipantEdges.get(surfacePos.toImmutable());
            if (participants != null) {
                for (String participant : participants) {
                    if (isOwnedByUpperRoad(participant, upperEdgeIds, elevatedRoadId)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isOwnedByUpperRoad(
            String ownerId,
            java.util.Set<String> upperEdgeIds,
            String elevatedRoadId) {
        if (ownerId == null || ownerId.isBlank()) {
            return false;
        }
        return upperEdgeIds.contains(ownerId)
            || (elevatedRoadId != null && elevatedRoadId.equals(ownerId));
    }
}
