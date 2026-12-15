package com.plot.plugin.road;

import com.plot.plugin.road.crossing.CrossingMaterializationFailure;
import com.plot.plugin.road.crossing.CrossingMaterializationReport;
import com.plot.plugin.road.crossing.CrossingReconcileResult;
import com.plot.plugin.road.crossing.RoadCrossingMaterializer;
import com.plot.plugin.road.crossing.RoadCrossingReconciler;
import com.plot.plugin.road.crossing.RoadStackCrossingReconciler;
import com.plot.plugin.road.crossing.SnapshotMaterialization;
import com.plot.plugin.road.pipeline.EdgeGenerationOutcome;
import com.plot.plugin.road.pipeline.EdgeGenerationResult;
import com.plot.plugin.road.pipeline.RoadEdgeGenerationOrdering;
import com.plot.plugin.road.pipeline.RoadGenerationResultAssembler;
import com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache;
import com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator;
import com.plot.plugin.road.pipeline.corridor.FinalPlacementIndex;
import com.plot.plugin.road.pipeline.corridor.JunctionConstructionReport;
import com.plot.plugin.road.pipeline.corridor.JunctionFinalVoxelValidator;
import com.plot.plugin.road.pipeline.corridor.JunctionProtectedOverburdenValidator;
import com.plot.plugin.road.pipeline.corridor.PlacementRecordColumnIndex;
import com.plot.plugin.road.pipeline.corridor.TunnelFinalVoxelValidator;
import com.plot.plugin.road.pipeline.corridor.TunnelJunctionConnectivityPass;
import com.plot.plugin.road.pipeline.corridor.TunnelJunctionShellPass;
import com.plot.plugin.road.pipeline.profile.AdjacentJunctionProfileContinuity;
import com.plot.plugin.road.pipeline.profile.VerticalProfileGenerationPolicy;
import com.plot.plugin.road.profile.RoadProfileChartData;
import com.plot.plugin.road.profile.RoadProfileSamplingAssembler;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.alignment.DerivedCenterlineSynchronizer;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.api.world.IClientWorldAccess;
import com.plot.plugin.road.terrain.snapshot.SnapshotTerrainSampler;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.plot.core.terrain.TerrainSampler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 路网级道路生成入口
 */
public class RoadNetworkGenerator {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/RoadNetworkGenerator");

    /**
     * 路网生成结果：边与路口分域存储，并区分成功 / 跳过 / 失败。
     */
    public static class NetworkGenerationResult {
        private final Map<String, EdgeGenerationResult> edgeOutcomes = new LinkedHashMap<>();
        private final Map<String, RoadGenerationResult> edgeResults = new LinkedHashMap<>();
        private final Map<String, JunctionBlocks> junctionResults = new LinkedHashMap<>();
        private final Map<String, JunctionConstructionReport> junctionReports = new LinkedHashMap<>();
        private final Set<String> failedEdgeIds = new LinkedHashSet<>();
        private final Set<String> skippedEdgeIds = new LinkedHashSet<>();
        private final Set<String> skippedJunctionIds = new LinkedHashSet<>();
        private final Set<String> missingJunctionValidationIds = new LinkedHashSet<>();
        private final Set<String> failClosedJunctionIds = new LinkedHashSet<>();
        private final Set<String> protectedOverburdenViolationIds = new LinkedHashSet<>();
        private boolean finalPlacementAcceptanceFailed;
        private final List<CrossingMaterializationFailure> crossingMaterializationFailures = new ArrayList<>();
        private boolean crossingReconcileIncomplete;
        private final List<AdjacentJunctionProfileContinuity.Violation> adjacentJunctionProfileViolations =
            new ArrayList<>();
        private final List<String> warnings = new ArrayList<>();
        private final List<String> errors = new ArrayList<>();
        private Map<String, Integer> nodeElevations = Map.of();

        public Map<String, RoadGenerationResult> getEdgeResults() {
            return Collections.unmodifiableMap(edgeResults);
        }

        public Map<String, JunctionBlocks> getJunctionResults() {
            return Collections.unmodifiableMap(junctionResults);
        }

        public Map<String, JunctionConstructionReport> getJunctionReports() {
            return Collections.unmodifiableMap(junctionReports);
        }

        void mergeJunctionReport(JunctionConstructionReport report) {
            if (report == null || report.nodeId() == null || report.nodeId().isBlank()) {
                return;
            }
            junctionReports.merge(report.nodeId(), report, JunctionConstructionReport::merge);
        }

        /**
         * 将 postMerge 严重项写入 errors（阻断建造），轻微项写入 warnings。
         */
        void publishJunctionPostMergeDiagnostics(JunctionConstructionReport report) {
            if (report == null || report.nodeId() == null || report.nodeId().isBlank()) {
                return;
            }
            if (report.hasBlockingPostMergeIssues()) {
                errors.add("junction " + report.nodeId() + " postMerge blocking:"
                    + " missingSurface=" + report.postMergeMissingSurfaceColumns()
                    + " protectedLosses=" + report.postMergeProtectedLosses()
                    + " disconnectedTunnel=" + report.disconnectedTunnelComponents()
                    + " surfaceYMismatch=" + report.postMergeSurfaceYMismatches());
            }
            if (report.hasAdvisoryPostMergeIssues()) {
                warnings.add("junction " + report.nodeId() + " postMerge advisory:"
                    + " semanticMismatch=" + report.postMergeSurfaceSemanticMismatches()
                    + " undesignedProtrusions=" + report.postMergeUndesignedProtrusions()
                    + " crossLayerLeaks=" + report.crossLayerLeaks());
            }
        }

        public Set<String> getFailedEdgeIds() {
            return Collections.unmodifiableSet(failedEdgeIds);
        }

        public Set<String> getSkippedEdgeIds() {
            return Collections.unmodifiableSet(skippedEdgeIds);
        }

        public Set<String> getSkippedJunctionIds() {
            return Collections.unmodifiableSet(skippedJunctionIds);
        }

        public Set<String> getMissingJunctionValidationIds() {
            return Collections.unmodifiableSet(missingJunctionValidationIds);
        }

        public Set<String> getFailClosedJunctionIds() {
            return Collections.unmodifiableSet(failClosedJunctionIds);
        }

        public boolean hasFinalPlacementAcceptanceFailure() {
            return finalPlacementAcceptanceFailed;
        }

        void recordFinalPlacementAcceptance(FinalPlacementAcceptanceValidator.Report report) {
            recordFinalPlacementAcceptance(report, null, null);
        }

        void recordFinalPlacementAcceptance(
                FinalPlacementAcceptanceValidator.Report report,
                RoadGenerationResult aggregate,
                TerrainSampler terrain) {
            if (report == null) {
                finalPlacementAcceptanceFailed = false;
                return;
            }
            if (report.hasFloatingLightAdvisory()) {
                // 悬空灯仅警告，不置失败旗、不进建造门禁。
                warnings.add("finalPlacementFloatingLights=" + report.floatingTunnelLightCount()
                    + " (advisory, does not block build)");
            }
            if (aggregate != null) {
                if (aggregate.finalMedianMismatchCount > 0 || aggregate.unsupportedFinalMedianColumnCount > 0
                        || aggregate.missingFinalBridgeSupportCount > 0) {
                    warnings.add("facilitySupport:"
                        + " medianMismatches=" + aggregate.finalMedianMismatchCount
                        + " medianUnsupportedColumns=" + aggregate.unsupportedFinalMedianColumnCount
                        + " bridgeMissingSupport=" + aggregate.missingFinalBridgeSupportCount);
                }
                if (aggregate.finalMedianClearanceConflictCount > 0 || aggregate.finalBridgeSupportConflictCount > 0) {
                    warnings.add("facilityClearanceConflict:"
                        + " medianCells=" + aggregate.finalMedianClearanceConflictCount
                        + " bridgeCells=" + aggregate.finalBridgeSupportConflictCount);
                }
            }
            if (!report.hasBlockingIssues()) {
                // 干净报告必须清旗，避免热重载/重复汇总残留误拦。
                finalPlacementAcceptanceFailed = false;
                return;
            }
            finalPlacementAcceptanceFailed = true;
            errors.add("finalPlacementAcceptance:"
                + " missing=" + report.missingRoadSurfaceCount()
                + " wrongY=" + report.wrongElevationCount()
                + " wrongMaterialOrLayer=" + report.wrongMaterialOrLayerCount()
                + " unclearedCavity=" + report.unclearedTunnelCavityCount()
                + " missingLining=" + report.missingTunnelLiningCount()
                + " floatingLight=" + report.floatingTunnelLightCount());
            List<String> samples = FinalPlacementAcceptanceValidator.sampleSurfaceDefects(aggregate, 6);
            if (!samples.isEmpty()) {
                errors.add("finalPlacementSurfaceSamples: " + String.join(" | ", samples));
            }
            List<String> cavitySamples = TunnelFinalVoxelValidator.sampleUnclearedCavity(
                aggregate, terrain, 6);
            if (!cavitySamples.isEmpty()) {
                errors.add("finalPlacementCavitySamples: " + String.join(" | ", cavitySamples));
            }
            List<String> liningSamples = TunnelFinalVoxelValidator.sampleMissingLining(aggregate, 6);
            if (!liningSamples.isEmpty()) {
                errors.add("finalPlacementLiningSamples: " + String.join(" | ", liningSamples));
            }
        }

        public List<CrossingMaterializationFailure> getCrossingMaterializationFailures() {
            return Collections.unmodifiableList(crossingMaterializationFailures);
        }

        public List<AdjacentJunctionProfileContinuity.Violation> getAdjacentJunctionProfileViolations() {
            return Collections.unmodifiableList(adjacentJunctionProfileViolations);
        }

        public List<String> getWarnings() {
            return Collections.unmodifiableList(warnings);
        }

        public List<String> getErrors() {
            return Collections.unmodifiableList(errors);
        }

        public Map<String, Integer> getNodeElevations() {
            return nodeElevations;
        }

        void setNodeElevations(Map<String, Integer> nodeElevations) {
            this.nodeElevations = nodeElevations != null
                ? Collections.unmodifiableMap(nodeElevations)
                : Map.of();
        }

        void recordEdgeOutcome(String edgeId, EdgeGenerationResult outcome) {
            if (edgeId == null || outcome == null) {
                return;
            }
            // Preflight / hard-conflict failures are sticky: later SUCCESS must not clear them
            // or publish apply-able geometry for a blocked edge.
            if (failedEdgeIds.contains(edgeId)
                    && outcome.outcome() != EdgeGenerationOutcome.FAILED) {
                return;
            }
            edgeOutcomes.put(edgeId, outcome);
            switch (outcome.outcome()) {
                case SUCCESS -> edgeResults.put(edgeId, outcome.geometry());
                case SKIPPED -> {
                    skippedEdgeIds.add(edgeId);
                    if (!outcome.message().isBlank()) {
                        warnings.add("edge " + edgeId + ": " + outcome.message());
                    }
                }
                case FAILED -> {
                    failedEdgeIds.add(edgeId);
                    errors.add("edge " + edgeId + ": " + outcome.message());
                    edgeResults.remove(edgeId);
                    RoadGenerationResult geometry = outcome.geometry();
                    if (geometry != null
                            && (geometry.droppedSolidCount > 0 || !geometry.placementRecords.isEmpty())) {
                        edgeResults.put(edgeId, geometry);
                    }
                }
            }
        }

        void recordSkippedJunction(String nodeId, String reason) {
            if (nodeId == null) {
                return;
            }
            skippedJunctionIds.add(nodeId);
            if (reason != null && !reason.isBlank()) {
                warnings.add("junction " + nodeId + ": " + reason);
            }
        }

        void recordCrossingMaterialization(CrossingMaterializationReport report) {
            if (report == null || report.failures().isEmpty()) {
                return;
            }
            crossingMaterializationFailures.addAll(report.failures());
            for (CrossingMaterializationFailure failure : report.failures()) {
                errors.add("crossing " + failure.crossingId() + ": " + failure.detail());
            }
        }

        /**
         * Registry reconcile could not uniquely match crossings (AMBIGUOUS / INCOMPLETE).
         * Blocks construction the same way materialization failures do.
         */
        void recordCrossingReconcileIncomplete(String detail) {
            crossingReconcileIncomplete = true;
            errors.add(detail != null && !detail.isBlank()
                ? detail
                : "crossing reconcile incomplete: unresolved identity ambiguity");
        }

        public boolean hasCrossingReconcileIncomplete() {
            return crossingReconcileIncomplete;
        }

        void recordMissingJunctionValidation(String nodeId, String reason) {
            if (nodeId == null) {
                return;
            }
            missingJunctionValidationIds.add(nodeId);
            errors.add("junction " + nodeId + ": "
                + (reason != null && !reason.isBlank() ? reason : "expected validation result missing"));
        }

        void recordFailClosedJunction(String nodeId, String reason) {
            if (nodeId == null) {
                return;
            }
            failClosedJunctionIds.add(nodeId);
            errors.add("junction " + nodeId + " (fail-closed): "
                + (reason != null && !reason.isBlank() ? reason : "destructive clearance denied"));
        }

        void recordProtectedOverburdenViolation(String nodeId, String detail) {
            if (nodeId == null) {
                return;
            }
            protectedOverburdenViolationIds.add(nodeId);
            errors.add("junction " + nodeId + " protected overburden: "
                + (detail != null && !detail.isBlank() ? detail : "violation"));
        }

        void recordAdjacentJunctionProfileViolations(
                List<AdjacentJunctionProfileContinuity.Violation> violations) {
            if (violations == null || violations.isEmpty()) {
                return;
            }
            adjacentJunctionProfileViolations.addAll(violations);
            for (AdjacentJunctionProfileContinuity.Violation violation : violations) {
                String detail = violation.detail();
                if (violation.blocking()) {
                    errors.add(detail);
                } else {
                    warnings.add(detail);
                }
            }
        }

        public int successEdgeCount() {
            return (int) edgeOutcomes.values().stream()
                .filter(EdgeGenerationResult::isSuccess)
                .count();
        }

        public int totalEdgeCount() {
            return edgeOutcomes.size();
        }

        public boolean hasPartialFailure() {
            return !failedEdgeIds.isEmpty()
                || !skippedEdgeIds.isEmpty()
                || !skippedJunctionIds.isEmpty()
                || !crossingMaterializationFailures.isEmpty()
                || crossingReconcileIncomplete
                || !missingJunctionValidationIds.isEmpty()
                || !failClosedJunctionIds.isEmpty()
                || !protectedOverburdenViolationIds.isEmpty()
                || finalPlacementAcceptanceFailed
                || adjacentJunctionProfileViolations.stream().anyMatch(
                    AdjacentJunctionProfileContinuity.Violation::blocking)
                || junctionReports.values().stream()
                    .anyMatch(JunctionConstructionReport::hasBlockingPostMergeIssues);
        }

        /**
         * 供状态栏 / 建造面板展示的具体失败分类（避免一律显示「未生成道路」）。
         */
        public List<String> partialFailureDetails() {
            List<String> details = new ArrayList<>();
            if (!failedEdgeIds.isEmpty()) {
                details.add("failedEdges=" + failedEdgeIds.size() + " " + failedEdgeIds);
            }
            if (!skippedEdgeIds.isEmpty()) {
                details.add("skippedEdges=" + skippedEdgeIds.size() + " " + skippedEdgeIds);
            }
            if (!skippedJunctionIds.isEmpty()) {
                details.add("skippedJunctions=" + skippedJunctionIds.size() + " " + skippedJunctionIds);
            }
            if (!failClosedJunctionIds.isEmpty()) {
                details.add("failedJunctions=" + failClosedJunctionIds);
            }
            if (!protectedOverburdenViolationIds.isEmpty()) {
                details.add("protectedOverburdenViolations=" + protectedOverburdenViolationIds);
            }
            if (finalPlacementAcceptanceFailed) {
                details.add("finalPlacementAcceptanceFailed");
            }
            if (crossingReconcileIncomplete) {
                details.add("crossingReconcileIncomplete");
            }
            if (!crossingMaterializationFailures.isEmpty()) {
                details.add("crossingMaterializationFailures=" + crossingMaterializationFailures.size());
                for (CrossingMaterializationFailure failure : crossingMaterializationFailures) {
                    details.add("  crossing " + failure.crossingId() + ": " + failure.detail());
                }
            }
            if (!missingJunctionValidationIds.isEmpty()) {
                details.add("missingJunctionValidation=" + missingJunctionValidationIds);
            }
            for (JunctionConstructionReport report : junctionReports.values()) {
                if (report != null && report.hasBlockingPostMergeIssues()) {
                    details.add("postMergeBlocking node=" + report.nodeId()
                        + " missingSurface=" + report.postMergeMissingSurfaceColumns()
                        + " protectedLosses=" + report.postMergeProtectedLosses()
                        + " disconnectedTunnel=" + report.disconnectedTunnelComponents());
                }
            }
            for (AdjacentJunctionProfileContinuity.Violation violation : adjacentJunctionProfileViolations) {
                if (violation.blocking()) {
                    details.add(violation.detail());
                }
            }
            for (String error : errors) {
                if (error != null && !error.isBlank() && details.stream().noneMatch(error::equals)) {
                    details.add(error);
                }
            }
            return List.copyOf(details);
        }

        public boolean isEmpty() {
            return edgeResults.isEmpty() && junctionResults.isEmpty();
        }
    }

    /** 分帧预览：每帧生成的道路边数量。 */
    public static final int PREVIEW_EDGES_PER_TICK = 8;
    /** 分帧预览：每帧生成的路口数量。 */
    public static final int PREVIEW_JUNCTIONS_PER_TICK = 4;

    private final RoadGenerator roadGenerator;
    private final RoadJunctionGenerator junctionGenerator;
    /** Phase 2.6.3.3B / 2.6.3.4: 实例级有界加权 LRU 增量生成缓存。 */
    private RoadIncrementalGenerationCache incrementalCache = new RoadIncrementalGenerationCache();

    public RoadNetworkGenerator(RoadGenerator roadGenerator) {
        this.roadGenerator = roadGenerator;
        this.junctionGenerator = new RoadJunctionGenerator(roadGenerator);
    }

    public RoadIncrementalGenerationCache incrementalCache() {
        return incrementalCache;
    }

    /** APA02 / MCA06: 绑定共享的线程安全增量缓存实例（供隔离预览请求生成器或容量测试使用）。 */
    public void setIncrementalCache(RoadIncrementalGenerationCache cache) {
        this.incrementalCache = cache != null ? cache : new RoadIncrementalGenerationCache();
    }

    /** MCA06: 供等价性测试注入小容量加权缓存（生产默认使用有界默认预算）。 */
    void replaceIncrementalCacheForTest(RoadIncrementalGenerationCache cache) {
        setIncrementalCache(cache);
    }

    public void clearIncrementalCache() {
        incrementalCache.clear();
    }

    public void setIncrementalCacheEnabled(boolean enabled) {
        incrementalCache.setEnabled(enabled);
    }

    public TerrainSampler createTerrainSampler(net.minecraft.world.World world) {
        return roadGenerator.createTerrainSampler(world);
    }

    public com.plot.plugin.config.RoadSystemConfig getConfig() {
        return roadGenerator.getConfig();
    }

    public com.plot.api.world.ICoordinateService coordinateTransformer() {
        return roadGenerator.coordinateTransformer();
    }

    /**
     * 在路网快照上生成，避免预览/落地修改 live 派生 {@code centerlinePoints}。
     */
    public NetworkGenerationResult generateAll(RoadNetwork network, TerrainSampler terrain) {
        RoadNetworkPreviewSession session = beginPreviewSession(network, terrain);
        if (!session.isValid()) {
            return new NetworkGenerationResult();
        }
        preparePreviewSession(session);
        runPreviewSessionToCompletion(session);
        return session.networkResult();
    }

    private void runPreviewSessionToCompletion(RoadNetworkPreviewSession session) {
        while (session.hasMoreEdges()) {
            tickPreviewSessionEdges(session, Integer.MAX_VALUE);
        }
        // 先路口铺装确定权威高程场，再写隧道壳顶衬，避免壳层另起一套标高。
        while (session.hasMoreJunctions()) {
            tickPreviewSessionJunctions(session, Integer.MAX_VALUE);
        }
        applyPreviewSessionTunnelConnectivity(session);
        logGenerationSummary(session.networkResult(), session.nodeElevations());
    }

    /**
     * 开启分帧预览会话（快照 + 队列）；{@link #preparePreviewSession} 完成地形采样与标高决议。
     * <p>
     * 生成在 {@link RoadCrossingMaterializer#materializeForSnapshot(RoadNetwork)} 副本上运行，
     * 仅物化 registry 中已注册的 Crossing，不修改 live 路网拓扑。
     */
    public RoadNetworkPreviewSession beginPreviewSession(RoadNetwork network, TerrainSampler terrain) {
        long beginStarted = System.nanoTime();
        if (network == null || terrain == null || network.getEdges().isEmpty()) {
            return RoadNetworkPreviewSession.empty(network);
        }
        // 先拷贝再 reconcile：不得改写 live 路网的 Crossing registry。
        RoadNetwork workingCopy = network.snapshot();
        NetworkGenerationResult networkResult = new NetworkGenerationResult();
        IntersectionResult reconcileResult = reconcileCrossingsForGeneration(
            workingCopy, com.plot.plugin.road.async.RoadPreviewCancellationToken.none(), roadGenerator.getConfig());
        if (reconcileResult == IntersectionResult.INCOMPLETE) {
            networkResult.recordCrossingReconcileIncomplete(
                "crossing reconcile incomplete: unresolved match ambiguity");
            // Fail-closed: do not materialize an ambiguous registry into buildable topology.
            List<RoadEdge> edges = RoadEdgeGenerationOrdering.sortForGeneration(
                workingCopy,
                new ArrayList<>(workingCopy.getEdges().values()));
            List<RoadNode> junctionNodes = RoadNetworkPreviewSession.collectJunctionNodes(workingCopy);
            RoadNetworkPreviewSession session = new RoadNetworkPreviewSession(
                network,
                workingCopy,
                networkResult,
                terrain,
                edges,
                junctionNodes);
            session.recordBeginSessionNanos(System.nanoTime() - beginStarted);
            return session;
        }
        // workingCopy 已与 live 隔离，就地物化，避免二次 snapshot。
        SnapshotMaterialization materialization =
            RoadCrossingMaterializer.materializeOwnedWorkingCopyWithReport(workingCopy);
        RoadNetwork generationNetwork = materialization.network();
        networkResult.recordCrossingMaterialization(materialization.report());
        List<RoadEdge> edges = RoadEdgeGenerationOrdering.sortForGeneration(
            generationNetwork,
            new ArrayList<>(generationNetwork.getEdges().values()));
        List<RoadNode> junctionNodes = RoadNetworkPreviewSession.collectJunctionNodes(generationNetwork);
        RoadNetworkPreviewSession session = new RoadNetworkPreviewSession(
            network,
            generationNetwork,
            networkResult,
            terrain,
            edges,
            junctionNodes);
        session.recordBeginSessionNanos(System.nanoTime() - beginStarted);
        return session;
    }

    public RoadNetworkPreviewSession beginPreviewSession(RoadNetwork network, World world) {
        if (network == null || world == null) {
            return RoadNetworkPreviewSession.empty(network);
        }
        return beginPreviewSession(network, prepareTerrainForNetwork(network, world));
    }

    /**
     * Phase 2.6.4.2A (C + D): 100% 纯内存、零 World 访问的后台拓扑准备结果（施工足迹 + 交叉协调 + 物化 + 排序）。
     */
    public record PreparedPreviewTopology(
            RoadNetwork generationNetwork,
            NetworkGenerationResult networkResult,
            List<RoadEdge> orderedEdges,
            List<RoadNode> junctionNodes,
            Set<Long> conservativeConstructionChunks,
            long footprintNanos,
            long materializeNanos) {
    }

    /**
     * Phase 2.6.4.2A (C + D): 在后台线程安全执行保守施工区块足迹计算、交叉协调与路口物化。
     * 严禁访问 {@code World} 或 {@code MinecraftClient}；调用方必须先确保 {@code snapshotCopy} 与 {@code frozenCoords} 已严格隔离。
     */
    public static PreparedPreviewTopology preparePreviewTopologyPure(
            RoadNetwork snapshotCopy,
            com.plot.api.world.ICoordinateService frozenCoords,
            com.plot.plugin.config.RoadSystemConfig frozenConfig,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken) {
        var cancel = cancellationToken != null
            ? cancellationToken
            : com.plot.plugin.road.async.RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();
        if (snapshotCopy == null || snapshotCopy.getEdges().isEmpty()) {
            return new PreparedPreviewTopology(
                new RoadNetwork(), new NetworkGenerationResult(), List.of(), List.of(), Set.of(), 0L, 0L);
        }
        long matT0 = System.nanoTime();
        RoadNetwork workingCopy = snapshotCopy.snapshot();
        NetworkGenerationResult networkResult = new NetworkGenerationResult();
        IntersectionResult reconcileResult = reconcileCrossingsForGeneration(workingCopy, cancel, frozenConfig);
        cancel.throwIfCancelled();
        RoadNetwork generationNetwork;
        if (reconcileResult == IntersectionResult.INCOMPLETE) {
            networkResult.recordCrossingReconcileIncomplete(
                "crossing reconcile incomplete: unresolved match ambiguity");
            generationNetwork = workingCopy;
        } else {
            SnapshotMaterialization materialization =
                RoadCrossingMaterializer.materializeOwnedWorkingCopyWithReport(workingCopy, cancel);
            generationNetwork = materialization.network();
            networkResult.recordCrossingMaterialization(materialization.report());
        }
        cancel.throwIfCancelled();
        // BEP01: 在 L1 地形规划前先执行不依赖地形的几何同步（非权威纵断面剥离 + 派生中心线同步），
        // 确保 L1 采集、标高求解、L2 采集与实际生成四者共享完全一致的几何基准。
        synchronizeGenerationGeometryPure(generationNetwork, frozenConfig, cancel);
        cancel.throwIfCancelled();
        // BGE03: 保守施工区块足迹必须在交叉物化与几何同步之后、基于权威 generationNetwork 计算，
        // 避免同步后派生中心线新增覆盖区块漏出地形失效检测保护集。
        long fpT0 = System.nanoTime();
        Set<Long> footprint = RoadCorridorTerrainPrefetch.computeConservativeNetworkChunkFootprint(
            generationNetwork, frozenCoords, frozenConfig, 1, cancel);
        long fpElapsed = System.nanoTime() - fpT0;
        cancel.throwIfCancelled();
        List<RoadEdge> edges = RoadEdgeGenerationOrdering.sortForGeneration(
            generationNetwork,
            new ArrayList<>(generationNetwork.getEdges().values()));
        List<RoadNode> junctionNodes = RoadNetworkPreviewSession.collectJunctionNodes(generationNetwork);
        long matElapsed = Math.max(0L, (System.nanoTime() - matT0) - fpElapsed);
        return new PreparedPreviewTopology(
            generationNetwork, networkResult, edges, junctionNodes, footprint, fpElapsed, matElapsed);
    }

    /** 主线程将后台已物化的拓扑结果与世界采样器及请求捕获的 clearEpoch 绑定为可执行会话。 */
    public RoadNetworkPreviewSession beginPreviewSessionFromPreparedTopology(
            RoadNetwork sourceNetwork,
            PreparedPreviewTopology topology,
            World world,
            long requestClearEpoch) {
        if (topology == null || topology.orderedEdges().isEmpty() || world == null) {
            return RoadNetworkPreviewSession.empty(sourceNetwork);
        }
        TerrainSampler terrain = prepareTerrainForNetwork(topology.generationNetwork(), world);
        return beginPreviewSessionFromPreparedTopology(sourceNetwork, topology, terrain, requestClearEpoch);
    }

    /** 离线/测试及统一内部入口：绑定后台物化拓扑、地形采样器与请求捕获的 clearEpoch。 */
    public RoadNetworkPreviewSession beginPreviewSessionFromPreparedTopology(
            RoadNetwork sourceNetwork,
            PreparedPreviewTopology topology,
            TerrainSampler terrain,
            long requestClearEpoch) {
        if (topology == null || topology.orderedEdges().isEmpty() || terrain == null) {
            return RoadNetworkPreviewSession.empty(sourceNetwork);
        }
        RoadNetworkPreviewSession session = new RoadNetworkPreviewSession(
            sourceNetwork,
            topology.generationNetwork(),
            topology.networkResult(),
            terrain,
            topology.orderedEdges(),
            topology.junctionNodes());
        session.recordBeginSessionNanos(topology.materializeNanos());
        if (requestClearEpoch >= 0L) {
            session.bindIncrementalCacheClearEpoch(requestClearEpoch);
        }
        return session;
    }

    /**
     * Phase 2.6.4.2A (B + E): 后台纵断面图表装配与隔离快照全网合并结果。
     */
    public record PreparedAggregationResult(
            Map<String, RoadProfileChartData> roadProfiles,
            RoadGenerationResult aggregate,
            long profileAssembleNanos,
            long mergeTotalNanos,
            boolean validationCompleted,
            long validateTotalNanos,
            long overburdenStripNanos,
            long indexBuildNanos,
            long junctionValidateNanos,
            long acceptanceNanos) {

        public PreparedAggregationResult(
                Map<String, RoadProfileChartData> roadProfiles,
                RoadGenerationResult aggregate,
                long profileAssembleNanos,
                long mergeTotalNanos) {
            this(roadProfiles, aggregate, profileAssembleNanos, mergeTotalNanos, false, 0L, 0L, 0L, 0L, 0L);
        }
    }

    /**
     * APB01 / P643-03 (BCG02): 在客户端主线程 / 世界所属线程仅预捕获真正影响聚合结果的去重路灯世界状态；
     * 路口光栅化撤销占位走 {@code getPreviewUndoPlaceholderBlockIdAt}，不再同步扫描全部路口 Solid 原语。
     */
    public com.plot.plugin.road.async.CapturedWorldBlockSnapshot captureWorldSnapshotForAggregation(
            RoadNetworkPreviewSession session) {
        if (session == null || !session.isValid()) {
            return com.plot.plugin.road.async.CapturedWorldBlockSnapshot.empty();
        }
        return com.plot.plugin.road.async.CapturedWorldBlockSnapshot.captureForPreviewAggregation(
            session.networkResult().getEdgeResults().values(),
            roadGenerator.coordinateTransformer(),
            roadGenerator.testPipelineHost().projectionHandler());
    }

    /**
     * Phase 2.6.4.2A (B + E) + Phase 2.6.4.3 (P643-04 / BCG01):
     * 在后台单 Worker 线程执行纵断面图表装配、全网合并，以及当使用不可变 {@link SnapshotTerrainSampler} 时的
     * 完整 7 步纯内存终态校验（严格保留原顺序：全网聚合 → 非法覆土清理 → 构建最终索引 → 路口完整性校验 →
     * 隧道终态校验 → 最终施工验收 → 相邻路口纵断连续性检查）。
     */
    public PreparedAggregationResult computeProfilesAndMergePure(
            RoadNetworkPreviewSession session,
            com.plot.plugin.road.async.CapturedWorldBlockSnapshot worldSnapshot,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken) {
        var cancel = cancellationToken != null
            ? cancellationToken
            : com.plot.plugin.road.async.RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();
        long profilesStarted = System.nanoTime();
        Map<String, RoadProfileChartData> roadProfiles = RoadProfileSamplingAssembler.assembleAll(
            session.generationNetwork(),
            session.networkResult().getEdgeResults(),
            roadGenerator.getConfig(),
            cancel);
        long profileNanos = System.nanoTime() - profilesStarted;
        cancel.throwIfCancelled();

        com.plot.plugin.road.pipeline.RoadGenerationPipelineHost snapshotHost =
            new com.plot.plugin.road.pipeline.RoadGenerationPipelineHost(
                roadGenerator.getConfig(),
                roadGenerator.coordinateTransformer(),
                worldSnapshot != null
                    ? worldSnapshot.asSnapshotProjectionService()
                    : com.plot.plugin.road.async.CapturedWorldBlockSnapshot.empty().asSnapshotProjectionService());
        long mergeStarted = System.nanoTime();
        RoadGenerationResult aggregate = RoadGenerationResultAssembler.aggregateNetwork(
            session.generationNetwork(),
            session.networkResult().getEdgeResults().values(),
            session.networkResult().getJunctionResults(),
            snapshotHost,
            false,
            cancel);
        long mergeNanos = System.nanoTime() - mergeStarted;
        cancel.throwIfCancelled();

        // P643-04 (BCG01): 仅当地形为不可变 SnapshotTerrainSampler 时在后台完成全部终态校验，零实时 World 读取
        if (session.terrain() instanceof com.plot.plugin.road.terrain.snapshot.SnapshotTerrainSampler) {
            long valStarted = System.nanoTime();
            RoadNetwork profileNetwork = session.generationNetwork();
            NetworkGenerationResult networkResult = session.networkResult();
            List<RoadNode> junctions = session.junctionNodes();
            Set<String> skipped = networkResult.getSkippedJunctionIds();

            try (var ignoredStationing = new com.plot.plugin.road.station.RoadStationingReadCache(profileNetwork).activate();
                 var ignoredCancel = com.plot.plugin.road.pipeline.RoadEdgeCancellation.activate(cancel)) {
                Runnable valHook = BACKGROUND_VALIDATION_TEST_HOOK;
                if (valHook != null) {
                    valHook.run();
                }
                cancel.throwIfCancelled();
                // Step 2: 非法覆土清理（FVD06 共享权限索引）
                long stripT0 = System.nanoTime();
                var preStripPerms = JunctionProtectedOverburdenValidator.ClearancePermissions.build(aggregate);
                for (RoadNode node : junctions) {
                    cancel.throwIfCancelled();
                    if (node == null || node.getDegree() < 3 || skipped.contains(node.getId())) {
                        continue;
                    }
                    JunctionBlocks jb = networkResult.getJunctionResults().get(node.getId());
                    if (jb == null) {
                        continue;
                    }
                    int stripped = JunctionProtectedOverburdenValidator.stripUnauthorizedOverburdenAir(
                        jb, aggregate, preStripPerms);
                    if (stripped > 0) {
                        LOGGER.info("路口 {} 已剔除封闭洞顶以上非法覆土空气 {} 格", node.getId(), stripped);
                    }
                }
                long stripNanos = System.nanoTime() - stripT0;
                cancel.throwIfCancelled();

                // Step 3: 构建最终索引
                long idxT0 = System.nanoTime();
                var postStripPerms = JunctionProtectedOverburdenValidator.ClearancePermissions.build(aggregate);
                FinalPlacementIndex finalIndex = FinalPlacementIndex.build(aggregate);
                PlacementRecordColumnIndex columnIndex = finalIndex.placements();
                long idxNanos = System.nanoTime() - idxT0;
                cancel.throwIfCancelled();

                // Step 4: 路口完整性校验
                long jValT0 = System.nanoTime();
                for (RoadNode node : junctions) {
                    cancel.throwIfCancelled();
                    if (node == null || node.getDegree() < 3 || skipped.contains(node.getId())) {
                        continue;
                    }
                    validateOneJunctionPostMerge(
                        node, networkResult, aggregate, columnIndex, finalIndex, session.terrain(), postStripPerms);
                }
                long jValNanos = System.nanoTime() - jValT0;
                cancel.throwIfCancelled();

                // Step 5 & 6: 隧道终态校验 + 最终施工验收 + 相邻路口纵断连续性
                long accT0 = System.nanoTime();
                TunnelFinalVoxelValidator.applyReportToResult(
                    aggregate, TunnelFinalVoxelValidator.validate(aggregate, session.terrain()));
                FinalPlacementAcceptanceValidator.Report acceptance =
                    FinalPlacementAcceptanceValidator.applyToAggregate(aggregate, finalIndex);
                long accNanos = System.nanoTime() - accT0;
                aggregate.assembleAcceptanceNanos = accNanos;
                networkResult.recordFinalPlacementAcceptance(acceptance, aggregate, session.terrain());
                networkResult.recordAdjacentJunctionProfileViolations(
                    AdjacentJunctionProfileContinuity.find(
                        profileNetwork,
                        networkResult.getNodeElevations(),
                        roadGenerator.getConfig()));
                long valTotalNanos = System.nanoTime() - valStarted;
                return new PreparedAggregationResult(
                    roadProfiles, aggregate, profileNanos, mergeNanos,
                    true, valTotalNanos, stripNanos, idxNanos, jValNanos, accNanos);
            }
        }

        return new PreparedAggregationResult(roadProfiles, aggregate, profileNanos, mergeNanos);
    }

    /** G44-10 测试专用钩子：仅在测试主动注入时触发，用于验证后台终态校验运行中取消。生产恒为 null。 */
    static volatile Runnable BACKGROUND_VALIDATION_TEST_HOOK;

    /** 主线程将后台完成的纵断面装配、全网合并（及可选后台终态校验）结果交接给会话。 */
    public void applyPreparedAggregationToSession(
            RoadNetworkPreviewSession session,
            PreparedAggregationResult prepared) {
        if (session == null || prepared == null) {
            return;
        }
        session.recordProfileAssembleNanos(prepared.profileAssembleNanos());
        session.setPendingRoadProfiles(prepared.roadProfiles());
        session.recordMergeTotalNanos(prepared.mergeTotalNanos());
        if (session.frameDiagnostics() != null) {
            session.frameDiagnostics().recordAggregationMerge(prepared.mergeTotalNanos());
        }
        session.setPendingAggregate(prepared.aggregate());
        if (prepared.validationCompleted()) {
            session.recordValidateTotalNanos(prepared.validateTotalNanos());
            session.setOverburdenStripComplete(true);
            session.setCompletedPreview(new PreviewResult(
                session.generationNetwork(),
                prepared.aggregate(),
                session.networkResult().getEdgeResults(),
                session.networkResult().getNodeElevations(),
                session.networkResult(),
                prepared.roadProfiles()));
            session.setAggregationStep(RoadNetworkPreviewSession.AggregationStep.DONE);
        } else {
            session.setAggregationStep(RoadNetworkPreviewSession.AggregationStep.VALIDATE);
        }
    }

    /**
     * 预览/纵断面采样前解析走廊地形：缓存命中则用服务端预取快照，否则非阻塞启动预取并先用客户端采样。
     */
    public TerrainSampler prepareTerrainForNetwork(RoadNetwork network, World world) {
        TerrainSampler clientSampler = roadGenerator.createTerrainSampler(world);
        return RoadCorridorTerrainPrefetch.resolve(
            network,
            world,
            roadGenerator.coordinateTransformer(),
            roadGenerator.getConfig(),
            roadGenerator::estimateCanvasUnitsPerBlock,
            clientSampler);
    }

    /**
     * Phase 2.6.4.2B.3 (B3-02): 不可变后台全网标高与纵断面预备结果。
     * <p>
     * 在后台工作线程仅基于一级列级地形快照（{@code COLUMN_READY}）与隔离拓扑快照完成求解；
     * 主线程消费后直接复用该结果进入下游生成，严禁再次执行 {@code Prepare} 重复求解。
     */
    public record PreparedElevationResult(
            RoadNetwork synchronizedGenerationNetwork,
            Map<String, Integer> nodeElevations,
            Map<String, String> failedEdgeMessages,
            Set<String> conflictNodeIds,
            long prepareNanos) {

        public PreparedElevationResult {
            nodeElevations = nodeElevations == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(nodeElevations));
            failedEdgeMessages = failedEdgeMessages == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(failedEdgeMessages));
            conflictNodeIds = conflictNodeIds == null
                ? Set.of()
                : Collections.unmodifiableSet(new LinkedHashSet<>(conflictNodeIds));
            prepareNanos = Math.max(0L, prepareNanos);
        }

        public static PreparedElevationResult empty() {
            return new PreparedElevationResult(new RoadNetwork(), Map.of(), Map.of(), Set.of(), 0L);
        }
    }

    /**
     * BEP01 / BEP02: 纯内存、不依赖地形的生成路网几何同步核心（权威纵断面识别 + 非权威剖面剥离 + 派生中心线同步）。
     * 幂等操作，可安全用于拓扑准备阶段（L1 规划前）及同步/后台 Prepare 共享核心。
     */
    public static void synchronizeGenerationGeometryPure(
            RoadNetwork generationNetwork,
            com.plot.plugin.config.RoadSystemConfig config,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken) {
        var cancel = cancellationToken != null
            ? cancellationToken
            : com.plot.plugin.road.async.RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();
        if (generationNetwork == null || config == null) {
            return;
        }
        long pStage = com.plot.plugin.road.pipeline.RoadEdgeStageProfiler.start();
        Set<String> confirmedProfiles = new LinkedHashSet<>();
        for (var road : generationNetwork.getRoads().values()) {
            cancel.throwIfCancelled();
            if (com.plot.plugin.road.vertical.ResolvedProfileAuthority.usesEditedProfileForGeneration(generationNetwork, road)) {
                confirmedProfiles.add(road.getId());
            }
        }
        pStage = com.plot.plugin.road.pipeline.RoadEdgeStageProfiler.record("prep_01_confirmed_profiles", pStage);
        cancel.throwIfCancelled();

        int strippedProfiles = VerticalProfileGenerationPolicy.applyGenerationProfileAuthority(generationNetwork);
        if (strippedProfiles > 0) {
            LOGGER.debug("生成快照已剥离 {} 条道路的非权威设计纵断面", strippedProfiles);
        }
        pStage = com.plot.plugin.road.pipeline.RoadEdgeStageProfiler.record("prep_02_strip_non_authority", pStage);
        cancel.throwIfCancelled();

        int synchronizedRoads = DerivedCenterlineSynchronizer.synchronizeAll(
            generationNetwork,
            config.getPathSampleDistance());
        if (synchronizedRoads > 0) {
            // Rebuilding a derived polyline cache from the same horizontal design
            // must not demote a previously confirmed vertical design on this snapshot.
            for (String id : confirmedProfiles) {
                cancel.throwIfCancelled();
                var road = generationNetwork.getRoad(id);
                if (road != null) {
                    road.setEditedGeometrySignature(
                        com.plot.plugin.road.vertical.EditedProfileGeometry.signature(generationNetwork, road));
                }
            }
            LOGGER.debug("生成前已在快照上同步 {} 条道路的设计平面线形到派生中心线", synchronizedRoads);
        }
        com.plot.plugin.road.pipeline.RoadEdgeStageProfiler.record("prep_03_sync_centerlines", pStage);
    }

    /**
     * BEP02: 同步与后台 Prepare 共享的唯一权威标高准备核心。
     * <p>
     * 在调用方已激活的 {@link com.plot.plugin.road.station.RoadStationingReadCache} 上执行
     * 纵断面权威判定、非权威剖面剥离、派生中心线同步、桩号域预检、全网标高求解与硬冲突收集。
     */
    private static PreparedElevationResult prepareElevationCore(
            RoadNetwork generationNetwork,
            com.plot.plugin.config.RoadSystemConfig config,
            RoadGenerator solverRoadGenerator,
            TerrainSampler terrain,
            com.plot.plugin.road.station.RoadStationingReadCache stationingCache,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken) {
        var cancel = cancellationToken != null
            ? cancellationToken
            : com.plot.plugin.road.async.RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();
        long prepareStarted = System.nanoTime();
        synchronizeGenerationGeometryPure(generationNetwork, config, cancel);
        cancel.throwIfCancelled();

        Map<String, String> failedEdgeMessages = new LinkedHashMap<>();
        Map<String, Integer> nodeElevations;
        Set<String> conflictNodeIds = new LinkedHashSet<>();
        try (var ignored = stationingCache.activate()) {
            long pStage = com.plot.plugin.road.pipeline.RoadEdgeStageProfiler.start();
            // Fail-closed preflight: illegal EDITED / unreliable design map must not generate.
            for (var road : generationNetwork.getRoads().values()) {
                cancel.throwIfCancelled();
                var resolution = com.plot.plugin.road.vertical.ResolvedProfileAuthority
                    .resolve(generationNetwork, road);
                if (resolution.blocksGeneration()) {
                    String message = "edited vertical alignment is not valid for generation on road "
                        + road.getId() + " (" + resolution.editedValidity() + ")";
                    for (String edgeId : road.getOrderedSegmentIds()) {
                        failedEdgeMessages.put(edgeId, message);
                    }
                    continue;
                }
                if (!resolution.usesEditedProfile()) {
                    continue;
                }
                if (com.plot.plugin.road.station.RoadStationing.domainMap(generationNetwork, road)
                        .isReliable()) {
                    continue;
                }
                String message = "design vertical alignment requires a reliable station domain map for road "
                    + road.getId();
                for (String edgeId : road.getOrderedSegmentIds()) {
                    failedEdgeMessages.put(edgeId, message);
                }
            }
            pStage = com.plot.plugin.road.pipeline.RoadEdgeStageProfiler.record("prep_04_preflight_domain_map", pStage);
            cancel.throwIfCancelled();

            // W04: do not auto-smooth confirmed EDITED curves before generation.
            var nodeElevationResult = solverRoadGenerator.resolveNetworkNodeElevationsDetailed(
                generationNetwork,
                terrain,
                cancel);
            pStage = com.plot.plugin.road.pipeline.RoadEdgeStageProfiler.record("prep_05_resolve_node_elevations", pStage);
            cancel.throwIfCancelled();

            nodeElevations = nodeElevationResult.heights();
            if (nodeElevationResult.hasHardConflicts()) {
                for (String nodeId : nodeElevationResult.conflictNodeIds()) {
                    cancel.throwIfCancelled();
                    conflictNodeIds.add(nodeId);
                    RoadNode conflictNode = generationNetwork.getNode(nodeId);
                    if (conflictNode == null) {
                        continue;
                    }
                    String message = "hard elevation conflict at node " + nodeId
                        + " samples=" + nodeElevationResult.conflictSamples().getOrDefault(nodeId, List.of());
                    for (String edgeId : conflictNode.getConnectedEdgeIds()) {
                        failedEdgeMessages.put(edgeId, message);
                    }
                }
            }
            com.plot.plugin.road.pipeline.RoadEdgeStageProfiler.record("prep_06_hard_conflicts", pStage);
        }
        long prepareElapsed = System.nanoTime() - prepareStarted;
        return new PreparedElevationResult(
            generationNetwork,
            nodeElevations,
            failedEdgeMessages,
            conflictNodeIds,
            prepareElapsed);
    }

    /**
     * Phase 2.6.4.2B.3 (B3-02 + B3-04 + B3-05) / BEP02: 在后台工作线程纯内存执行全网标高与纵断面预备阶段。
     * <p>
     * 复用唯一权威核心 {@link #prepareElevationCore}，在 Worker 线程独立创建并关闭
     * {@link com.plot.plugin.road.station.RoadStationingReadCache}，绝不触碰实时 {@code World} 或主线程会话。
     */
    public static PreparedElevationResult prepareElevationPure(
            RoadNetwork topologyGenerationNetwork,
            com.plot.plugin.config.RoadSystemConfig frozenConfig,
            com.plot.api.world.ICoordinateService frozenCoords,
            TerrainSampler l1Sampler,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken) {
        var cancel = cancellationToken != null
            ? cancellationToken
            : com.plot.plugin.road.async.RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();
        if (topologyGenerationNetwork == null
                || topologyGenerationNetwork.getEdges().isEmpty()
                || frozenConfig == null
                || frozenCoords == null
                || l1Sampler == null) {
            return PreparedElevationResult.empty();
        }
        RoadNetwork generationNetwork = topologyGenerationNetwork.snapshot();
        // B3-04: 使用空快照投影服务（零实时 World/BlockProjectionHandler 访问，任何意外读取立即 fail-closed）
        RoadGenerator pureRoadGenerator = new RoadGenerator(
            frozenConfig,
            frozenCoords,
            com.plot.plugin.road.async.CapturedWorldBlockSnapshot.empty().asSnapshotProjectionService());
        // B3-04: Worker 线程独立创建并关闭 RoadStationingReadCache，不与主线程会话共享
        var workerStationingCache = new com.plot.plugin.road.station.RoadStationingReadCache(generationNetwork);
        return prepareElevationCore(
            generationNetwork,
            frozenConfig,
            pureRoadGenerator,
            l1Sampler,
            workerStationingCache,
            cancel);
    }

    /**
     * Phase 2.6.4.2B.3 (B3-02 + B3-03): 直接复用后台已完成的 {@link PreparedElevationResult} 与
     * {@code GENERATION_READY} 地形采样器创建主线程预览会话。
     * <p>
     * 返回的会话 {@link RoadNetworkPreviewSession#isPrepared()} 立即为 {@code true}，
     * {@link RoadNetworkPreviewSession#prepareInvocationCount()} 为 {@code 1}，
     * 下游进入 {@code EDGES} 前绝不再重复执行 {@link #preparePreviewSession(RoadNetworkPreviewSession)}。
     */
    public RoadNetworkPreviewSession beginPreviewSessionFromPreparedElevation(
            RoadNetwork sourceNetwork,
            PreparedPreviewTopology topology,
            PreparedElevationResult preparedElevation,
            TerrainSampler generationTerrain,
            long requestClearEpoch) {
        if (topology == null
                || preparedElevation == null
                || preparedElevation.synchronizedGenerationNetwork() == null
                || preparedElevation.synchronizedGenerationNetwork().getEdges().isEmpty()
                || generationTerrain == null) {
            return RoadNetworkPreviewSession.empty(sourceNetwork);
        }
        RoadNetwork generationNetwork = preparedElevation.synchronizedGenerationNetwork().snapshot();
        NetworkGenerationResult networkResult = topology.networkResult() != null
            ? topology.networkResult()
            : new NetworkGenerationResult();
        networkResult.setNodeElevations(preparedElevation.nodeElevations());
        for (Map.Entry<String, String> failed : preparedElevation.failedEdgeMessages().entrySet()) {
            networkResult.recordEdgeOutcome(
                failed.getKey(),
                com.plot.plugin.road.pipeline.EdgeGenerationResult.failed(failed.getValue()));
        }
        List<RoadEdge> orderedEdges = RoadEdgeGenerationOrdering.sortForGeneration(
            generationNetwork,
            new ArrayList<>(generationNetwork.getEdges().values()));
        List<RoadNode> junctionNodes = RoadNetworkPreviewSession.collectJunctionNodes(generationNetwork);
        RoadNetworkPreviewSession session = new RoadNetworkPreviewSession(
            sourceNetwork,
            generationNetwork,
            networkResult,
            generationTerrain,
            orderedEdges,
            junctionNodes);
        session.recordBeginSessionNanos(topology.materializeNanos());
        session.recordPrepareSessionNanos(preparedElevation.prepareNanos());
        if (requestClearEpoch >= 0L) {
            session.bindIncrementalCacheClearEpoch(requestClearEpoch);
        } else {
            session.bindIncrementalCacheClearEpoch(incrementalCache.clearEpoch());
        }
        if (incrementalCache.isEnabled()
                && session.isTerrainSessionStillValid()
                && !session.incrementalWorldSessionKey().isBlank()) {
            incrementalCache.purgeStaleEntries(
                session.incrementalWorldSessionKey(),
                session.terrainEpoch());
        }
        session.markPreparedFromBackground();
        return session;
    }

    /** 准备阶段：同步派生中心线并决议节点标高（BEP02：复用唯一权威核心 {@link #prepareElevationCore}）。 */
    public void preparePreviewSession(RoadNetworkPreviewSession session) {
        if (session == null || !session.isValid() || session.isPrepared() || session.isCancelled()) {
            return;
        }
        // MCA04: 新会话启动前主动释放已确认永不再命中的旧地形世代/旧世界会话条目
        if (incrementalCache.isEnabled()
                && session.isTerrainSessionStillValid()
                && !session.incrementalWorldSessionKey().isBlank()) {
            incrementalCache.purgeStaleEntries(
                session.incrementalWorldSessionKey(),
                session.terrainEpoch());
        }
        // APB03 / IEC01: 若会话已在请求捕获时预绑定 incrementalCacheClearEpoch，严禁在延迟进入准备阶段时覆盖为新世代
        if (session.incrementalCacheClearEpoch() < 0L) {
            session.bindIncrementalCacheClearEpoch(incrementalCache.clearEpoch());
        }
        if (session.isCancelled()) {
            return;
        }
        PreparedElevationResult prepared = prepareElevationCore(
            session.generationNetwork(),
            roadGenerator.getConfig(),
            roadGenerator,
            session.terrain(),
            session.stationingCache(),
            session.cancellationToken());
        session.networkResult().setNodeElevations(prepared.nodeElevations());
        for (Map.Entry<String, String> failed : prepared.failedEdgeMessages().entrySet()) {
            session.networkResult().recordEdgeOutcome(
                failed.getKey(),
                com.plot.plugin.road.pipeline.EdgeGenerationResult.failed(failed.getValue()));
        }
        session.markPrepared();
        session.recordPrepareSessionNanos(prepared.prepareNanos());
        if (session.frameDiagnostics() != null) {
            session.frameDiagnostics().recordPrepare(prepared.prepareNanos());
        }
    }

    /**
     * Phase 2.6.4.2B.4.1 (B41-02 / B41-03): 不可变后台单条道路边批量生成结果。
     * <p>
     * 后台 Worker 严格按 {@link RoadEdgeGenerationOrdering} 顺序逐条执行，绝不修改主线程 {@link RoadNetworkPreviewSession}；
     * 完成后一次性交付控制线程写入会话并进入 {@code JUNCTIONS}。
     */
    public record PreparedEdgesResult(
            Map<String, com.plot.plugin.road.pipeline.EdgeGenerationResult> edgeOutcomes,
            int processedEdgeCount,
            long edgeGenerationNanos,
            long maxSingleEdgeNanos) {

        public PreparedEdgesResult {
            edgeOutcomes = edgeOutcomes == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(edgeOutcomes));
            processedEdgeCount = Math.max(0, processedEdgeCount);
            edgeGenerationNanos = Math.max(0L, edgeGenerationNanos);
            maxSingleEdgeNanos = Math.max(0L, maxSingleEdgeNanos);
        }

        public static PreparedEdgesResult empty() {
            return new PreparedEdgesResult(Map.of(), 0, 0L, 0L);
        }
    }

    /**
     * B41-04 / BGE04: 主线程在提交后台道路边生成前捕获的唯一所有权输入快照。
     * <ul>
     *   <li>{@code ownedWorkerNetwork} 拥有独立所有权，Worker 直接消费而不再重复 {@code snapshot()}；</li>
     *   <li>{@code orderedEdgeIds} 为不可变有序边 ID 列表，彻底避免跨线程持有主线程 {@code RoadEdge} 对象；</li>
     *   <li>后台 Worker 绝不持有或读取主线程 {@link RoadNetworkPreviewSession} 引用。</li>
     * </ul>
     */
    public record BackgroundEdgeInput(
            RoadNetwork ownedWorkerNetwork,
            List<String> orderedEdgeIds,
            Map<String, Integer> nodeElevations,
            Set<String> preflightFailedEdgeIds,
            TerrainSampler generationTerrain) {

        public BackgroundEdgeInput {
            orderedEdgeIds = orderedEdgeIds == null ? List.of() : List.copyOf(orderedEdgeIds);
            nodeElevations = nodeElevations == null ? Map.of() : Map.copyOf(nodeElevations);
            preflightFailedEdgeIds = preflightFailedEdgeIds == null ? Set.of() : Set.copyOf(preflightFailedEdgeIds);
        }

        /** 兼容别名：返回唯一所有权的 Worker 工作路网副本。 */
        public RoadNetwork workerNetworkSnapshot() {
            return ownedWorkerNetwork;
        }
    }

    /** B41-04 / BGE04: 在控制线程提取后台道路边生成所需的唯一所有权隔离输入快照。 */
    public static BackgroundEdgeInput captureBackgroundEdgeInput(RoadNetworkPreviewSession session) {
        if (session == null || !session.isValid()) {
            return new BackgroundEdgeInput(new RoadNetwork(), List.of(), Map.of(), Set.of(), null);
        }
        List<RoadEdge> edges = session.orderedEdgesSnapshot();
        List<String> edgeIds = new ArrayList<>(edges.size());
        for (RoadEdge edge : edges) {
            if (edge != null && edge.getId() != null) {
                edgeIds.add(edge.getId());
            }
        }
        return new BackgroundEdgeInput(
            session.generationNetwork().snapshot(),
            edgeIds,
            Map.copyOf(session.nodeElevations()),
            Set.copyOf(session.networkResult().getFailedEdgeIds()),
            session.terrain());
    }

    /**
     * B41-02 / BGE02: 后台预览生成专用严格投影服务（Edges 与 Junctions 共用）。
     * <p>
     * BGE02 语义分离：
     * <ul>
     *   <li>{@link com.plot.api.world.IBlockProjectionService#getPreviewUndoPlaceholderBlockIdAt(BlockPos)}
     *       专用于预览期光栅化撤销占位，显式返回 {@code "minecraft:air"}（实际施工时由
     *       {@code GenerateRoadCommand} 重新读取权威世界基线）；</li>
     *   <li>{@link com.plot.api.world.IBlockProjectionService#getBlockIdAt(BlockPos)} 与
     *       {@link com.plot.api.world.IBlockProjectionService#getSetBlockArgumentAt(BlockPos)}
     *       一律 fail-closed 抛出 {@link UnsupportedOperationException}，杜绝真实方块查询误将未知方块当作空气。</li>
     * </ul>
     */
    public static final com.plot.api.world.IBlockProjectionService BACKGROUND_PREVIEW_PROJECTION_SERVICE =
        new com.plot.api.world.IBlockProjectionService() {
            @Override
            public com.plot.api.world.PlacementReadiness checkWorldModificationReadiness() {
                throw new UnsupportedOperationException(
                    "BGE02 VIOLATION: Background generation must not check live world readiness");
            }

            @Override
            public String getBlockIdAt(net.minecraft.util.math.BlockPos pos) {
                throw new UnsupportedOperationException(
                    "BGE02 VIOLATION: Background generation must not query real live world block ID at " + pos
                        + "; use CapturedWorldBlockSnapshot for real block reads");
            }

            @Override
            public String getPreviewUndoPlaceholderBlockIdAt(net.minecraft.util.math.BlockPos pos) {
                return "minecraft:air";
            }

            @Override
            public String getSetBlockArgumentAt(net.minecraft.util.math.BlockPos pos) {
                throw new UnsupportedOperationException(
                    "BGE02 VIOLATION: Background generation must not read live world block state at " + pos);
            }

            @Override
            public boolean setBlockAt(net.minecraft.util.math.BlockPos pos, String blockId) {
                throw new UnsupportedOperationException(
                    "BGE02 VIOLATION: Background generation must not mutate live world at " + pos);
            }
        };

    /**
     * BGE04: 零重复复制的后台道路边生成入口——直接消费 {@link BackgroundEdgeInput} 持有的唯一所有权工作路网与不可变边 ID 列表。
     */
    public static PreparedEdgesResult generateEdgesPure(
            BackgroundEdgeInput ownedInput,
            com.plot.plugin.config.RoadSystemConfig frozenConfig,
            com.plot.api.world.ICoordinateService frozenCoords,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken,
            java.util.concurrent.atomic.AtomicInteger progressCounter) {
        if (ownedInput == null) {
            return PreparedEdgesResult.empty();
        }
        return generateEdgesPureOwned(
            ownedInput.ownedWorkerNetwork(),
            ownedInput.orderedEdgeIds(),
            ownedInput.nodeElevations(),
            ownedInput.preflightFailedEdgeIds(),
            frozenConfig,
            frozenCoords,
            ownedInput.generationTerrain(),
            cancellationToken,
            progressCounter);
    }

    /**
     * Phase 2.6.4.2B.4.1 (B41-02 / B41-03 / B41-04 / B41-05 / B41-06):
     * 离线测试与通用后台道路边生成入口（内部防御性复制路网以保证调用方隔离）。
     */
    public static PreparedEdgesResult generateEdgesPure(
            RoadNetwork authoritativeGenerationNetwork,
            List<RoadEdge> orderedEdges,
            Map<String, Integer> nodeElevations,
            Set<String> preflightFailedEdgeIds,
            com.plot.plugin.config.RoadSystemConfig frozenConfig,
            com.plot.api.world.ICoordinateService frozenCoords,
            TerrainSampler generationTerrain,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken,
            java.util.concurrent.atomic.AtomicInteger progressCounter) {
        if (authoritativeGenerationNetwork == null || orderedEdges == null || orderedEdges.isEmpty()) {
            return PreparedEdgesResult.empty();
        }
        List<String> edgeIds = new ArrayList<>(orderedEdges.size());
        for (RoadEdge edge : orderedEdges) {
            if (edge != null && edge.getId() != null) {
                edgeIds.add(edge.getId());
            }
        }
        return generateEdgesPureOwned(
            authoritativeGenerationNetwork.snapshot(),
            edgeIds,
            nodeElevations,
            preflightFailedEdgeIds,
            frozenConfig,
            frozenCoords,
            generationTerrain,
            cancellationToken,
            progressCounter);
    }

    private static PreparedEdgesResult generateEdgesPureOwned(
            RoadNetwork ownedWorkerNetwork,
            List<String> orderedEdgeIds,
            Map<String, Integer> nodeElevations,
            Set<String> preflightFailedEdgeIds,
            com.plot.plugin.config.RoadSystemConfig frozenConfig,
            com.plot.api.world.ICoordinateService frozenCoords,
            TerrainSampler generationTerrain,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken,
            java.util.concurrent.atomic.AtomicInteger progressCounter) {
        var cancel = cancellationToken != null
            ? cancellationToken
            : com.plot.plugin.road.async.RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();
        if (ownedWorkerNetwork == null
                || orderedEdgeIds == null
                || orderedEdgeIds.isEmpty()
                || frozenConfig == null
                || frozenCoords == null
                || generationTerrain == null) {
            return PreparedEdgesResult.empty();
        }
        long totalStarted = System.nanoTime();
        Map<String, Integer> elevations = nodeElevations != null ? Map.copyOf(nodeElevations) : Map.of();
        Set<String> failedIds = preflightFailedEdgeIds != null ? Set.copyOf(preflightFailedEdgeIds) : Set.of();
        RoadGenerator pureRoadGenerator = new RoadGenerator(
            frozenConfig,
            frozenCoords,
            BACKGROUND_PREVIEW_PROJECTION_SERVICE);

        Map<String, com.plot.plugin.road.pipeline.EdgeGenerationResult> outcomes = new LinkedHashMap<>();
        int processed = 0;
        long maxSingleEdgeNanos = 0L;
        try (var ignoredStationing = new com.plot.plugin.road.station.RoadStationingReadCache(ownedWorkerNetwork).activate();
             var ignoredCancel = com.plot.plugin.road.pipeline.RoadEdgeCancellation.activate(cancel)) {
            for (String edgeId : orderedEdgeIds) {
                cancel.throwIfCancelled();
                if (edgeId == null) {
                    continue;
                }
                processed++;
                if (failedIds.contains(edgeId)) {
                    if (progressCounter != null) {
                        progressCounter.set(processed);
                    }
                    continue;
                }
                RoadEdge edge = ownedWorkerNetwork.getEdge(edgeId);
                if (edge == null) {
                    if (progressCounter != null) {
                        progressCounter.set(processed);
                    }
                    continue;
                }
                long edgeStarted = System.nanoTime();
                RoadNode start = ownedWorkerNetwork.getNode(edge.getStartNodeId());
                RoadNode end = ownedWorkerNetwork.getNode(edge.getEndNodeId());
                com.plot.plugin.road.pipeline.EdgeGenerationResult edgeOutcome =
                    pureRoadGenerator.generateEdgeOutcome(
                        ownedWorkerNetwork, edge, start, end, generationTerrain, elevations);
                outcomes.put(edgeId, edgeOutcome);
                long edgeElapsed = System.nanoTime() - edgeStarted;
                if (edgeElapsed > maxSingleEdgeNanos) {
                    maxSingleEdgeNanos = edgeElapsed;
                }
                if (progressCounter != null) {
                    progressCounter.set(processed);
                }
            }
        }
        long totalElapsed = System.nanoTime() - totalStarted;
        return new PreparedEdgesResult(outcomes, processed, totalElapsed, maxSingleEdgeNanos);
    }

    /**
     * Phase 2.6.4.2B.4.1 (B41-04 / B41-07): 在客户端控制线程安全接收后台单条道路边批量结果，
     * 恢复控制线程对 {@link RoadNetworkPreviewSession} 的唯一所有权并准备进入 {@code JUNCTIONS}。
     */
    public void applyPreparedEdgesToSession(
            RoadNetworkPreviewSession session,
            PreparedEdgesResult preparedEdges) {
        if (session == null || !session.isValid() || preparedEdges == null) {
            return;
        }
        NetworkGenerationResult networkResult = session.networkResult();
        for (Map.Entry<String, com.plot.plugin.road.pipeline.EdgeGenerationResult> entry
                : preparedEdges.edgeOutcomes().entrySet()) {
            networkResult.recordEdgeOutcome(entry.getKey(), entry.getValue());
        }
        session.advanceEdges(preparedEdges.processedEdgeCount());
        session.recordEdgeGenerationNanos(preparedEdges.edgeGenerationNanos());
        session.markEdgesGeneratedInBackground();
    }

    /**
     * Phase 2.6.4.2B.4.2 (B42-07): 后台单 Worker 按原有顺序批量生成全部路口后的不可变结果契约。
     */
    public record PreparedJunctionsResult(
            Map<String, JunctionBlocks> generatedJunctions,
            Map<String, String> skippedJunctionReasons,
            Map<String, String> failClosedJunctionReasons,
            List<com.plot.plugin.road.pipeline.corridor.JunctionConstructionReport> junctionReports,
            Map<String, String> pinnedElevatedRoadIds,
            int processedJunctionCount,
            long junctionGenerationNanos,
            long maxSingleJunctionNanos) {

        public PreparedJunctionsResult {
            generatedJunctions = generatedJunctions == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(generatedJunctions));
            skippedJunctionReasons = skippedJunctionReasons == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(skippedJunctionReasons));
            failClosedJunctionReasons = failClosedJunctionReasons == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(failClosedJunctionReasons));
            junctionReports = junctionReports == null ? List.of() : List.copyOf(junctionReports);
            pinnedElevatedRoadIds = pinnedElevatedRoadIds == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(pinnedElevatedRoadIds));
            processedJunctionCount = Math.max(0, processedJunctionCount);
            junctionGenerationNanos = Math.max(0L, junctionGenerationNanos);
            maxSingleJunctionNanos = Math.max(0L, maxSingleJunctionNanos);
        }

        public static PreparedJunctionsResult empty() {
            return new PreparedJunctionsResult(
                Map.of(), Map.of(), Map.of(), List.of(), Map.of(), 0, 0L, 0L);
        }
    }

    /**
     * Phase 2.6.4.2B.4.2 (B42-02 / B42-03): 控制线程在提交后台路口生成前捕获的隔离输入快照。
     * <ul>
     *   <li>{@code ownedWorkerNetwork} 拥有独立所有权，避免 {@code pinResolvedElevatedRoadId} 并发修改主线程节点；</li>
     *   <li>{@code orderedJunctionNodeIds} 为不可变有序路口节点 ID 列表，保持与主线程完全一致的生成顺序；</li>
     *   <li>{@code edgeResultsView} 为只读映射视图（不复制大型道路体素结果），在后台执行期间由
     *       {@code RoadNetworkPreviewJob} 保证主线程不并发修改 {@code session}。</li>
     * </ul>
     */
    public record BackgroundJunctionInput(
            RoadNetwork ownedWorkerNetwork,
            List<String> orderedJunctionNodeIds,
            Map<String, Integer> nodeElevations,
            Map<String, RoadGenerationResult> edgeResultsView,
            Set<String> failedEdgeIds,
            Set<String> skippedEdgeIds,
            TerrainSampler generationTerrain) {

        public BackgroundJunctionInput {
            orderedJunctionNodeIds = orderedJunctionNodeIds == null ? List.of() : List.copyOf(orderedJunctionNodeIds);
            nodeElevations = nodeElevations == null ? Map.of() : Map.copyOf(nodeElevations);
            edgeResultsView = edgeResultsView == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(edgeResultsView));
            failedEdgeIds = failedEdgeIds == null ? Set.of() : Set.copyOf(failedEdgeIds);
            skippedEdgeIds = skippedEdgeIds == null ? Set.of() : Set.copyOf(skippedEdgeIds);
        }
    }

    /** B42-02 / B42-03: 在控制线程提取后台路口生成输入（零大型道路体素复制）。 */
    public static BackgroundJunctionInput captureBackgroundJunctionInput(RoadNetworkPreviewSession session) {
        if (session == null || !session.isValid()) {
            return new BackgroundJunctionInput(
                new RoadNetwork(), List.of(), Map.of(), Map.of(), Set.of(), Set.of(), null);
        }
        List<RoadNode> nodes = session.junctionNodes();
        List<String> nodeIds = new ArrayList<>(nodes.size());
        for (RoadNode node : nodes) {
            if (node != null && node.getId() != null) {
                nodeIds.add(node.getId());
            }
        }
        NetworkGenerationResult nr = session.networkResult();
        return new BackgroundJunctionInput(
            session.generationNetwork().snapshot(),
            nodeIds,
            Map.copyOf(session.nodeElevations()),
            Collections.unmodifiableMap(new LinkedHashMap<>(nr.getEdgeResults())),
            Set.copyOf(nr.getFailedEdgeIds()),
            Set.copyOf(nr.getSkippedEdgeIds()),
            session.terrain());
    }

    /**
     * Phase 2.6.4.2B.4.2 (B42-03 / B42-04 / B42-06):
     * 零重复复制的后台路口生成入口——直接消费 {@link BackgroundJunctionInput} 在单 Worker 内按原顺序依次生成全部路口。
     */
    public static PreparedJunctionsResult generateJunctionsPure(
            BackgroundJunctionInput ownedInput,
            com.plot.plugin.config.RoadSystemConfig frozenConfig,
            com.plot.api.world.ICoordinateService frozenCoords,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken,
            java.util.concurrent.atomic.AtomicInteger progressCounter) {
        if (ownedInput == null) {
            return PreparedJunctionsResult.empty();
        }
        return generateJunctionsPureOwned(
            ownedInput.ownedWorkerNetwork(),
            ownedInput.orderedJunctionNodeIds(),
            ownedInput.nodeElevations(),
            ownedInput.edgeResultsView(),
            ownedInput.failedEdgeIds(),
            ownedInput.skippedEdgeIds(),
            frozenConfig,
            frozenCoords,
            ownedInput.generationTerrain(),
            cancellationToken,
            progressCounter);
    }

    /** 离线测试及通用后台路口生成入口（内部防御性复制路网以保证调用方隔离）。 */
    public static PreparedJunctionsResult generateJunctionsPure(
            RoadNetwork authoritativeGenerationNetwork,
            List<RoadNode> orderedJunctionNodes,
            Map<String, Integer> nodeElevations,
            Map<String, RoadGenerationResult> edgeResults,
            Set<String> failedEdgeIds,
            Set<String> skippedEdgeIds,
            com.plot.plugin.config.RoadSystemConfig frozenConfig,
            com.plot.api.world.ICoordinateService frozenCoords,
            TerrainSampler generationTerrain,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken,
            java.util.concurrent.atomic.AtomicInteger progressCounter) {
        if (authoritativeGenerationNetwork == null || orderedJunctionNodes == null || orderedJunctionNodes.isEmpty()) {
            return PreparedJunctionsResult.empty();
        }
        List<String> nodeIds = new ArrayList<>(orderedJunctionNodes.size());
        for (RoadNode node : orderedJunctionNodes) {
            if (node != null && node.getId() != null) {
                nodeIds.add(node.getId());
            }
        }
        return generateJunctionsPureOwned(
            authoritativeGenerationNetwork.snapshot(),
            nodeIds,
            nodeElevations,
            edgeResults,
            failedEdgeIds,
            skippedEdgeIds,
            frozenConfig,
            frozenCoords,
            generationTerrain,
            cancellationToken,
            progressCounter);
    }

    private static PreparedJunctionsResult generateJunctionsPureOwned(
            RoadNetwork ownedWorkerNetwork,
            List<String> orderedJunctionNodeIds,
            Map<String, Integer> nodeElevations,
            Map<String, RoadGenerationResult> edgeResults,
            Set<String> failedEdgeIds,
            Set<String> skippedEdgeIds,
            com.plot.plugin.config.RoadSystemConfig frozenConfig,
            com.plot.api.world.ICoordinateService frozenCoords,
            TerrainSampler generationTerrain,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken,
            java.util.concurrent.atomic.AtomicInteger progressCounter) {
        var cancel = cancellationToken != null
            ? cancellationToken
            : com.plot.plugin.road.async.RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();
        if (ownedWorkerNetwork == null
                || orderedJunctionNodeIds == null
                || orderedJunctionNodeIds.isEmpty()
                || frozenConfig == null
                || frozenCoords == null
                || generationTerrain == null) {
            return PreparedJunctionsResult.empty();
        }
        long totalStarted = System.nanoTime();
        Map<String, Integer> elevations = nodeElevations != null ? Map.copyOf(nodeElevations) : Map.of();
        Map<String, RoadGenerationResult> safeEdgeResults = edgeResults != null ? edgeResults : Map.of();
        Set<String> failedIds = failedEdgeIds != null ? failedEdgeIds : Set.of();
        Set<String> skippedIds = skippedEdgeIds != null ? skippedEdgeIds : Set.of();

        RoadGenerator pureRoadGenerator = new RoadGenerator(
            frozenConfig,
            frozenCoords,
            BACKGROUND_PREVIEW_PROJECTION_SERVICE);
        RoadJunctionGenerator pureJunctionGenerator = new RoadJunctionGenerator(pureRoadGenerator);

        Map<String, JunctionBlocks> generated = new LinkedHashMap<>();
        Map<String, String> skipped = new LinkedHashMap<>();
        Map<String, String> failClosed = new LinkedHashMap<>();
        List<com.plot.plugin.road.pipeline.corridor.JunctionConstructionReport> reports = new ArrayList<>();
        Map<String, String> pinnedElevated = new LinkedHashMap<>();
        int processed = 0;
        long maxSingleJunctionNanos = 0L;

        try (var ignoredStationing = new com.plot.plugin.road.station.RoadStationingReadCache(ownedWorkerNetwork).activate();
             var ignoredCancel = com.plot.plugin.road.pipeline.RoadEdgeCancellation.activate(cancel)) {
            for (String nodeId : orderedJunctionNodeIds) {
                cancel.throwIfCancelled();
                if (nodeId == null) {
                    continue;
                }
                processed++;
                RoadNode node = ownedWorkerNetwork.getNode(nodeId);
                if (node == null) {
                    if (progressCounter != null) {
                        progressCounter.set(processed);
                    }
                    continue;
                }
                long junctionStarted = System.nanoTime();
                if (!shouldGenerateJunction(node, failedIds, skippedIds)) {
                    skipped.put(nodeId, "connected edge generation failed or skipped");
                    if (progressCounter != null) {
                        progressCounter.set(processed);
                    }
                    continue;
                }
                JunctionBlocks junctionBlocks;
                try {
                    junctionBlocks = pureJunctionGenerator.generateJunction(
                        node,
                        ownedWorkerNetwork,
                        generationTerrain,
                        elevations,
                        safeEdgeResults);
                    int dropped = junctionBlocks.getSolids().getDroppedDueToLimit()
                        + junctionBlocks.getElevatedSolids().getDroppedDueToLimit();
                    if (dropped > 0) {
                        throw new RoadGeometryUtils.CellScanException("Solid capacity exceeded, dropped " + dropped, null);
                    }
                } catch (RoadGeometryUtils.CellScanException ex) {
                    failClosed.put(nodeId, ex.getMessage());
                    if (progressCounter != null) progressCounter.set(processed);
                    continue;
                }
                cancel.throwIfCancelled();
                if (!junctionBlocks.isEmpty() || hasJunctionGenerationManifest(junctionBlocks)) {
                    generated.put(nodeId, junctionBlocks);
                } else {
                    skipped.put(nodeId, "no plaza generated");
                }
                if (junctionBlocks.constructionContext() != null
                        && junctionBlocks.constructionContext().failClosed()) {
                    failClosed.put(nodeId, junctionBlocks.constructionContext().failClosedReason());
                }
                if (junctionBlocks.report() != null) {
                    reports.add(junctionBlocks.report());
                }
                String resolvedElevated = node.getElevatedRoadId();
                if (resolvedElevated != null && !resolvedElevated.isBlank()) {
                    pinnedElevated.put(nodeId, resolvedElevated);
                }
                long junctionElapsed = System.nanoTime() - junctionStarted;
                if (junctionElapsed > maxSingleJunctionNanos) {
                    maxSingleJunctionNanos = junctionElapsed;
                }
                if (progressCounter != null) {
                    progressCounter.set(processed);
                }
            }
        }
        long totalElapsed = System.nanoTime() - totalStarted;
        return new PreparedJunctionsResult(
            generated, skipped, failClosed, reports, pinnedElevated, processed, totalElapsed, maxSingleJunctionNanos);
    }

    /**
     * Phase 2.6.4.2B.4.2 (B42-07): 在客户端控制线程安全接收后台全部路口结果，
     * 同步立交钉定状态、恢复控制线程唯一所有权并准备进入现有 {@code CONNECTIVITY}。
     */
    public void applyPreparedJunctionsToSession(
            RoadNetworkPreviewSession session,
            PreparedJunctionsResult preparedJunctions) {
        if (session == null || !session.isValid() || preparedJunctions == null) {
            return;
        }
        RoadNetwork generationNetwork = session.generationNetwork();
        for (Map.Entry<String, String> entry : preparedJunctions.pinnedElevatedRoadIds().entrySet()) {
            RoadNode node = generationNetwork.getNode(entry.getKey());
            if (node != null && (node.getElevatedRoadId() == null || node.getElevatedRoadId().isBlank())) {
                node.setElevatedRoadId(entry.getValue());
            }
        }
        NetworkGenerationResult networkResult = session.networkResult();
        for (Map.Entry<String, JunctionBlocks> entry : preparedJunctions.generatedJunctions().entrySet()) {
            networkResult.junctionResults.put(entry.getKey(), entry.getValue());
        }
        for (Map.Entry<String, String> entry : preparedJunctions.skippedJunctionReasons().entrySet()) {
            networkResult.recordSkippedJunction(entry.getKey(), entry.getValue());
        }
        for (Map.Entry<String, String> entry : preparedJunctions.failClosedJunctionReasons().entrySet()) {
            networkResult.recordFailClosedJunction(entry.getKey(), entry.getValue());
        }
        for (var report : preparedJunctions.junctionReports()) {
            networkResult.mergeJunctionReport(report);
        }
        session.advanceJunctions(preparedJunctions.processedJunctionCount());
        session.recordJunctionGenerationNanos(preparedJunctions.junctionGenerationNanos());
        session.markJunctionsGeneratedInBackground();
    }

    /**
     * Phase 2.6.4.2B.4.3 (B43-03 / BJG05): 后台单 Worker 按全网两阶段顺序（全部路口 Shell → 全部路口 Connectivity）
     * 执行隧道壳层与连通协调后的结果摘要。
     */
    public record PreparedConnectivityResult(
            int processedShellNodeCount,
            int processedConnectivityNodeCount,
            long shellNanos,
            long connectivityNanos,
            long totalNanos) {

        public PreparedConnectivityResult {
            processedShellNodeCount = Math.max(0, processedShellNodeCount);
            processedConnectivityNodeCount = Math.max(0, processedConnectivityNodeCount);
            shellNanos = Math.max(0L, shellNanos);
            connectivityNanos = Math.max(0L, connectivityNanos);
            totalNanos = Math.max(0L, totalNanos);
        }

        public static PreparedConnectivityResult empty() {
            return new PreparedConnectivityResult(0, 0, 0L, 0L, 0L);
        }
    }

    /**
     * Phase 2.6.4.2B.4.3 (B43-03): 明确转移唯一所有权的后台 Connectivity 工作上下文。
     * <p>
     * 避免为线程隔离深度复制整份大型道路边体素结果（{@code ownedEdgeResults}）与路口原语（{@code ownedJunctionResults}）；
     * 在后台 Worker 独占执行期间，控制线程通过 {@code waitingBackgroundConnectivity} 禁止访问或修改这些可变集合，
     * UI 仅允许读取独立原子进度计数。
     */
    public record BackgroundConnectivityInput(
            RoadNetwork ownedGenerationNetwork,
            List<String> orderedJunctionNodeIds,
            Map<String, Integer> nodeElevations,
            Map<String, RoadGenerationResult> ownedEdgeResults,
            Map<String, JunctionBlocks> ownedJunctionResults,
            Map<String, com.plot.plugin.road.pipeline.corridor.JunctionConstructionReport> ownedJunctionReports,
            TerrainSampler generationTerrain) {

        public BackgroundConnectivityInput {
            orderedJunctionNodeIds = orderedJunctionNodeIds == null ? List.of() : List.copyOf(orderedJunctionNodeIds);
            nodeElevations = nodeElevations == null ? Map.of() : Map.copyOf(nodeElevations);
        }
    }

    /** B43-03: 控制线程移交 Connectivity 唯一所有权工作上下文（零大型体素深拷贝）。 */
    public static BackgroundConnectivityInput captureBackgroundConnectivityInput(RoadNetworkPreviewSession session) {
        if (session == null || !session.isValid()) {
            return new BackgroundConnectivityInput(
                new RoadNetwork(), List.of(), Map.of(), Map.of(), Map.of(), Map.of(), null);
        }
        List<RoadNode> nodes = session.junctionNodes();
        List<String> nodeIds = new ArrayList<>(nodes.size());
        for (RoadNode node : nodes) {
            if (node != null && node.getId() != null) {
                nodeIds.add(node.getId());
            }
        }
        NetworkGenerationResult nr = session.networkResult();
        return new BackgroundConnectivityInput(
            session.generationNetwork(),
            nodeIds,
            Map.copyOf(session.nodeElevations()),
            nr.getEdgeResults(),
            nr.getJunctionResults(),
            nr.junctionReports,
            session.terrain());
    }

    /**
     * Phase 2.6.4.2B.4.3 (BJG04 / BJG05 / B43-04 / B43-05 / B43-06):
     * 在单后台 Worker 线程严格按两阶段顺序执行全网隧道壳层与连通协调：
     * <ol>
     *   <li>第一阶段：按原有序路口节点列表依次完成全部路口 {@link TunnelJunctionShellPass}；</li>
     *   <li>第二阶段：按原有序路口节点列表依次完成全部路口 {@link TunnelJunctionConnectivityPass}；</li>
     * </ol>
     * 严禁按单路口交替执行 Shell 与 Connectivity；撤销占位仅通过
     * {@link #BACKGROUND_PREVIEW_PROJECTION_SERVICE}{@code ::getPreviewUndoPlaceholderBlockIdAt} 供给，
     * 严禁访问实时 {@code World} 或真实 {@code BlockProjectionHandler}。
     */
    public static PreparedConnectivityResult generateConnectivityPure(
            BackgroundConnectivityInput ownedInput,
            com.plot.plugin.config.RoadSystemConfig frozenConfig,
            com.plot.api.world.ICoordinateService frozenCoords,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken,
            java.util.concurrent.atomic.AtomicInteger progressCounter) {
        var cancel = cancellationToken != null
            ? cancellationToken
            : com.plot.plugin.road.async.RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();
        if (ownedInput == null
                || ownedInput.ownedGenerationNetwork() == null
                || ownedInput.orderedJunctionNodeIds().isEmpty()
                || ownedInput.ownedEdgeResults() == null
                || ownedInput.ownedEdgeResults().isEmpty()
                || frozenConfig == null
                || frozenCoords == null
                || ownedInput.generationTerrain() == null) {
            return PreparedConnectivityResult.empty();
        }
        long totalStarted = System.nanoTime();
        RoadNetwork network = ownedInput.ownedGenerationNetwork();
        RoadGenerator pureRoadGenerator = new RoadGenerator(
            frozenConfig,
            frozenCoords,
            BACKGROUND_PREVIEW_PROJECTION_SERVICE);
        TunnelJunctionConnectivityPass.PreviousBlockResolver undoPlaceholderResolver =
            BACKGROUND_PREVIEW_PROJECTION_SERVICE::getPreviewUndoPlaceholderBlockIdAt;

        int shellProcessed = 0;
        int connProcessed = 0;
        long shellNanos;
        long connectivityNanos;
        try (var ignoredStationing = new com.plot.plugin.road.station.RoadStationingReadCache(network).activate();
             var ignoredCancel = com.plot.plugin.road.pipeline.RoadEdgeCancellation.activate(cancel)) {
            // 第一阶段（BJG05）：全网全部路口 Tunnel Shell
            long shellT0 = System.nanoTime();
            for (String nodeId : ownedInput.orderedJunctionNodeIds()) {
                cancel.throwIfCancelled();
                if (nodeId == null) {
                    continue;
                }
                TunnelJunctionShellPass.apply(
                    network,
                    ownedInput.ownedEdgeResults(),
                    ownedInput.nodeElevations(),
                    frozenConfig,
                    frozenCoords,
                    pureRoadGenerator::estimateCanvasUnitsPerBlock,
                    ownedInput.generationTerrain(),
                    pureRoadGenerator::getBlockIdFromMaterial,
                    undoPlaceholderResolver,
                    ownedInput.ownedJunctionResults(),
                    Set.of(nodeId));
                shellProcessed++;
                if (progressCounter != null) {
                    progressCounter.set(shellProcessed);
                }
            }
            shellNanos = System.nanoTime() - shellT0;

            // 第二阶段（BJG05）：全网全部路口 Tunnel Connectivity
            long connT0 = System.nanoTime();
            for (String nodeId : ownedInput.orderedJunctionNodeIds()) {
                cancel.throwIfCancelled();
                if (nodeId == null) {
                    continue;
                }
                TunnelJunctionConnectivityPass.apply(
                    network,
                    ownedInput.ownedEdgeResults(),
                    ownedInput.nodeElevations(),
                    frozenConfig,
                    frozenCoords,
                    pureRoadGenerator::estimateCanvasUnitsPerBlock,
                    undoPlaceholderResolver,
                    ownedInput.ownedJunctionReports(),
                    ownedInput.generationTerrain(),
                    Set.of(nodeId),
                    ownedInput.ownedJunctionResults());
                connProcessed++;
                if (progressCounter != null) {
                    progressCounter.set(shellProcessed + connProcessed);
                }
            }
            connectivityNanos = System.nanoTime() - connT0;
        }
        long totalElapsed = System.nanoTime() - totalStarted;
        return new PreparedConnectivityResult(
            shellProcessed, connProcessed, shellNanos, connectivityNanos, totalElapsed);
    }

    /**
     * Phase 2.6.4.2B.4.3 (B43-07): 在客户端控制线程恢复所有权并标记 {@code tunnelConnectivityApplied}，
     * 避免后续 Aggregation 阶段重复执行 Shell/Connectivity。
     */
    public void applyPreparedConnectivityToSession(
            RoadNetworkPreviewSession session,
            PreparedConnectivityResult preparedConnectivity) {
        if (session == null || !session.isValid() || preparedConnectivity == null) {
            return;
        }
        session.recordTunnelConnectivityNanos(preparedConnectivity.totalNanos());
        session.markTunnelConnectivityAppliedFromBackground();
    }

    /** @return 本帧处理的边数 */
    public int tickPreviewSessionEdges(RoadNetworkPreviewSession session, int maxEdges) {
        return tickPreviewSessionEdges(session, maxEdges, Long.MAX_VALUE);
    }

    /** Yield between items once the frame budget is consumed; always finish one item. */
    public int tickPreviewSessionEdges(RoadNetworkPreviewSession session, int maxEdges, long budgetNanos) {
        long started = System.nanoTime();
        int processed = 0;
        if (session == null || !session.isPrepared() || maxEdges <= 0) {
            return 0;
        }
        List<RoadEdge> batch = session.edgeBatch(maxEdges);
        if (batch.isEmpty()) {
            return 0;
        }
        Map<String, Integer> nodeElevations = session.nodeElevations();
        RoadNetwork generationNetwork = session.generationNetwork();
        NetworkGenerationResult networkResult = session.networkResult();
        String worldSessionKey = session.incrementalWorldSessionKey();
        long sessionTerrainEpoch = session.terrainEpoch();
        boolean terrainCacheEligible = incrementalCache.isEnabled()
            && !worldSessionKey.isBlank()
            && session.terrain() != null
            && session.terrain().incrementalCacheTerrainIdentity() != null
            && !session.terrain().incrementalCacheTerrainIdentity().isBlank();
        java.util.function.Function<RoadNode, String> elevatedResolver =
            n -> roadGenerator.resolveElevatedRoadId(n, generationNetwork, session.terrain());
        try (var ignored = session.stationingCache().activate()) {
            for (RoadEdge edge : batch) {
                if (session.isCancelled()) break;
                if (processed > 0 && System.nanoTime() - started >= budgetNanos) break;
                processed++;
                // Preflight already blocked this edge — do not regenerate or overwrite FAIL.
                if (networkResult.getFailedEdgeIds().contains(edge.getId())) {
                    continue;
                }
                long edgeStarted = System.nanoTime();
                RoadNode start = generationNetwork.getNode(edge.getStartNodeId());
                RoadNode end = generationNetwork.getNode(edge.getEndNodeId());
                EdgeGenerationResult edgeOutcome = null;
                RoadIncrementalGenerationCache.EdgeCacheKey edgeCacheKey = null;
                // IGB05 / MCB05 / IEC01: 会话中途地形变化、世界重置或缓存被清理后立即停止读取与写入缓存；
                // 使用原子 clearEpoch 门禁读写，避免跨线程 clear/purge 竞态。
                long boundClearEpoch = session.incrementalCacheClearEpoch();
                boolean useIncrementalCache = terrainCacheEligible
                    && session.isTerrainSessionStillValid()
                    && session.isIncrementalCacheClearEpochValid(incrementalCache.clearEpoch());
                if (useIncrementalCache) {
                    long keyT0 = System.nanoTime();
                    edgeCacheKey = RoadIncrementalGenerationCache.computeEdgeKey(
                        generationNetwork,
                        edge,
                        start,
                        end,
                        roadGenerator.getConfig(),
                        roadGenerator.coordinateTransformer(),
                        session.terrain(),
                        nodeElevations,
                        worldSessionKey,
                        sessionTerrainEpoch,
                        session.incrementalKeyContext(),
                        elevatedResolver);
                    incrementalCache.recordKeyComputeNanos(System.nanoTime() - keyT0);
                    edgeOutcome = boundClearEpoch >= 0L
                        ? incrementalCache.getEdgeIfEpochMatches(edgeCacheKey, boundClearEpoch)
                        : incrementalCache.getEdge(edgeCacheKey);
                }
                if (edgeOutcome == null) {
                    edgeOutcome = roadGenerator.generateEdgeOutcome(
                        generationNetwork, edge, start, end, session.terrain(), nodeElevations);
                    if (useIncrementalCache && edgeCacheKey != null && session.isTerrainSessionStillValid()) {
                        if (boundClearEpoch >= 0L) {
                            incrementalCache.putEdgeIfEpochMatches(
                                edgeCacheKey, edgeOutcome, worldSessionKey, sessionTerrainEpoch, boundClearEpoch);
                        } else {
                            incrementalCache.putEdge(edgeCacheKey, edgeOutcome, worldSessionKey, sessionTerrainEpoch);
                        }
                    }
                }
                if (edgeCacheKey != null) {
                    session.recordEdgeCacheKey(edge.getId(), edgeCacheKey);
                }
                networkResult.recordEdgeOutcome(edge.getId(), edgeOutcome);
                long edgeElapsed = System.nanoTime() - edgeStarted;
                if (session.frameDiagnostics() != null) {
                    session.frameDiagnostics().recordSingleEdge(edgeElapsed);
                }
                long edgeMs = edgeElapsed / 1_000_000L;
                if (edgeMs >= 500L) {
                    LOGGER.info("预览边生成较慢 edge={} durationMs={}", edge.getId(), edgeMs);
                }
            }
        }
        session.advanceEdges(processed);
        session.recordEdgeGenerationNanos(System.nanoTime() - started);
        return processed;
    }

    /** @return 本帧处理的路口数 */
    public int tickPreviewSessionJunctions(RoadNetworkPreviewSession session, int maxJunctions) {
        return tickPreviewSessionJunctions(session, maxJunctions, Long.MAX_VALUE);
    }

    /** Yield between items once the frame budget is consumed; always finish one item. */
    public int tickPreviewSessionJunctions(RoadNetworkPreviewSession session, int maxJunctions, long budgetNanos) {
        long started = System.nanoTime();
        int processed = 0;
        if (session == null || !session.isPrepared() || maxJunctions <= 0) {
            return 0;
        }
        List<RoadNode> batch = session.junctionBatch(maxJunctions);
        if (batch.isEmpty()) {
            return 0;
        }
        Set<String> failedEdgeIds = session.networkResult().getFailedEdgeIds();
        Set<String> skippedEdgeIds = session.networkResult().getSkippedEdgeIds();
        Map<String, Integer> nodeElevations = session.nodeElevations();
        RoadNetwork generationNetwork = session.generationNetwork();
        NetworkGenerationResult networkResult = session.networkResult();
        String worldSessionKey = session.incrementalWorldSessionKey();
        long sessionTerrainEpoch = session.terrainEpoch();
        boolean terrainCacheEligible = incrementalCache.isEnabled()
            && !worldSessionKey.isBlank()
            && session.terrain() != null
            && session.terrain().incrementalCacheTerrainIdentity() != null
            && !session.terrain().incrementalCacheTerrainIdentity().isBlank();
        java.util.function.Function<RoadNode, String> elevatedResolver =
            n -> roadGenerator.resolveElevatedRoadId(n, generationNetwork, session.terrain());
        try (var ignored = session.stationingCache().activate()) {
            for (RoadNode node : batch) {
                if (session.isCancelled()) break;
                if (processed > 0 && System.nanoTime() - started >= budgetNanos) break;
                processed++;
                long junctionStarted = System.nanoTime();
                if (!shouldGenerateJunction(node, failedEdgeIds, skippedEdgeIds)) {
                    networkResult.recordSkippedJunction(
                        node.getId(),
                        "connected edge generation failed or skipped");
                    continue;
                }
                JunctionBlocks junctionBlocks = null;
                RoadIncrementalGenerationCache.JunctionCacheKey junctionCacheKey = null;
                long boundClearEpoch = session.incrementalCacheClearEpoch();
                boolean useIncrementalCache = terrainCacheEligible
                    && session.isTerrainSessionStillValid()
                    && session.isIncrementalCacheClearEpochValid(incrementalCache.clearEpoch());
                if (useIncrementalCache) {
                    long keyT0 = System.nanoTime();
                    junctionCacheKey = RoadIncrementalGenerationCache.computeJunctionKey(
                        generationNetwork,
                        node,
                        roadGenerator.getConfig(),
                        roadGenerator.coordinateTransformer(),
                        session.terrain(),
                        nodeElevations,
                        session.edgeCacheKeys(),
                        networkResult.getEdgeResults(),
                        worldSessionKey,
                        sessionTerrainEpoch,
                        session.incrementalKeyContext(),
                        elevatedResolver);
                    incrementalCache.recordKeyComputeNanos(System.nanoTime() - keyT0);
                    junctionBlocks = boundClearEpoch >= 0L
                        ? incrementalCache.getJunctionIfEpochMatches(junctionCacheKey, boundClearEpoch)
                        : incrementalCache.getJunction(junctionCacheKey);
                }
                if (junctionBlocks == null) {
                    try {
                        junctionBlocks =
                            junctionGenerator.generateJunction(
                                node,
                                generationNetwork,
                                session.terrain(),
                                nodeElevations,
                                networkResult.getEdgeResults());
                        int dropped = junctionBlocks.getSolids().getDroppedDueToLimit()
                            + junctionBlocks.getElevatedSolids().getDroppedDueToLimit();
                        if (dropped > 0) {
                            throw new RoadGeometryUtils.CellScanException("Solid capacity exceeded, dropped " + dropped, null);
                        }
                    } catch (RoadGeometryUtils.CellScanException ex) {
                        networkResult.recordFailClosedJunction(node.getId(), ex.getMessage());
                        continue;
                    }
                    if (useIncrementalCache && junctionCacheKey != null && session.isTerrainSessionStillValid()) {
                        if (boundClearEpoch >= 0L) {
                            incrementalCache.putJunctionIfEpochMatches(
                                junctionCacheKey, junctionBlocks, worldSessionKey, sessionTerrainEpoch, boundClearEpoch);
                        } else {
                            incrementalCache.putJunction(junctionCacheKey, junctionBlocks, worldSessionKey, sessionTerrainEpoch);
                        }
                    }
                }
                // 立交下层可能故意不铺广场（仅清障）；只要已写出校验清单就视为已生成，
                // 避免空 solids 被记成 skippedJunction → 误报「未生成道路」。
                if (!junctionBlocks.isEmpty() || hasJunctionGenerationManifest(junctionBlocks)) {
                    networkResult.junctionResults.put(node.getId(), junctionBlocks);
                } else {
                    networkResult.recordSkippedJunction(
                        node.getId(),
                        "no plaza generated");
                }
                if (junctionBlocks.constructionContext() != null
                        && junctionBlocks.constructionContext().failClosed()) {
                    networkResult.recordFailClosedJunction(
                        node.getId(),
                        junctionBlocks.constructionContext().failClosedReason());
                }
                if (junctionBlocks.report() != null) {
                    networkResult.mergeJunctionReport(junctionBlocks.report());
                }
                long junctionElapsed = System.nanoTime() - junctionStarted;
                if (session.frameDiagnostics() != null) {
                    session.frameDiagnostics().recordSingleJunction(junctionElapsed);
                }
                long junctionMs = junctionElapsed / 1_000_000L;
                if (junctionMs >= 500L) {
                    LOGGER.info("预览路口生成较慢 junction={} durationMs={}", node.getId(), junctionMs);
                }
            }
        }
        session.advanceJunctions(processed);
        session.recordJunctionGenerationNanos(System.nanoTime() - started);
        if (processed > 0) {
            session.recordMainThreadJunctionTickInvocation();
        }
        return processed;
    }

    /**
     * 边/路口完成后应用隧道路口壳与连通（同步路径一次跑完）。
     * 已应用过则跳过，避免汇总阶段重复重算。
     */
    public void applyPreviewSessionTunnelConnectivity(RoadNetworkPreviewSession session) {
        if (session == null || !session.isPrepared() || session.isTunnelConnectivityApplied()) {
            return;
        }
        long tunnelStarted = System.nanoTime();
        applyTunnelJunctionConnectivity(session);
        session.markTunnelConnectivityApplied();
        session.recordTunnelConnectivityNanos(System.nanoTime() - tunnelStarted);
    }

    /**
     * 分帧壳层+连通：每帧按预算处理若干路口，避免 CONNECTIVITY 单帧卡死。
     *
     * @return true 当壳层与连通都已完成
     */
    public boolean tickPreviewSessionTunnelConnectivity(
            RoadNetworkPreviewSession session,
            long budgetNanos) {
        if (session == null || !session.isPrepared()) {
            return true;
        }
        if (session.isTunnelConnectivityApplied()) {
            return true;
        }
        long started = System.nanoTime();
        List<RoadNode> junctions = session.junctionNodes();
        int processed = 0;
        if (session.tunnelPassStage() == 0) {
            while (session.tunnelShellIndex() < junctions.size()) {
                if (processed > 0 && System.nanoTime() - started >= budgetNanos) {
                    session.recordTunnelConnectivityNanos(System.nanoTime() - started);
                    return false;
                }
                RoadNode node = junctions.get(session.tunnelShellIndex());
                session.setTunnelShellIndex(session.tunnelShellIndex() + 1);
                processed++;
                if (node == null) {
                    continue;
                }
                long nodeStarted = System.nanoTime();
                applyTunnelJunctionShellForNodes(session, Set.of(node.getId()));
                long nodeMs = (System.nanoTime() - nodeStarted) / 1_000_000L;
                if (nodeMs >= 500L) {
                    LOGGER.info("预览隧道路口壳较慢 junction={} durationMs={}", node.getId(), nodeMs);
                }
            }
            session.setTunnelPassStage(1);
        }
        if (session.tunnelPassStage() == 1) {
            while (session.tunnelConnectivityIndex() < junctions.size()) {
                if (processed > 0 && System.nanoTime() - started >= budgetNanos) {
                    session.recordTunnelConnectivityNanos(System.nanoTime() - started);
                    return false;
                }
                RoadNode node = junctions.get(session.tunnelConnectivityIndex());
                session.setTunnelConnectivityIndex(session.tunnelConnectivityIndex() + 1);
                processed++;
                if (node == null) {
                    continue;
                }
                long nodeStarted = System.nanoTime();
                applyTunnelJunctionConnectivityForNodes(session, Set.of(node.getId()));
                long nodeMs = (System.nanoTime() - nodeStarted) / 1_000_000L;
                if (nodeMs >= 500L) {
                    LOGGER.info("预览隧道连通较慢 junction={} durationMs={}", node.getId(), nodeMs);
                }
            }
            session.markTunnelConnectivityApplied();
        }
        session.recordTunnelConnectivityNanos(System.nanoTime() - started);
        return true;
    }

    /**
     * 分帧汇总：每调用推进一档（纵断面装配 → 合并 → 校验），完成后返回 true。
     */
    public boolean tickPreviewSessionAggregation(RoadNetworkPreviewSession session) {
        return tickPreviewSessionAggregation(session, 8_000_000L);
    }

    public boolean tickPreviewSessionAggregation(RoadNetworkPreviewSession session, long budgetNanos) {
        if (session == null || !session.isValid() || session.isCancelled()) {
            return true;
        }
        if (session.aggregationStep() == RoadNetworkPreviewSession.AggregationStep.DONE
            && session.completedPreview() != null) {
            return true;
        }
        try (var ignored = session.stationingCache().activate()) {
            switch (session.aggregationStep()) {
                case PENDING, PROFILES -> {
                    applyPreviewSessionTunnelConnectivity(session);
                    long profilesStarted = System.nanoTime();
                    Map<String, RoadProfileChartData> roadProfiles = RoadProfileSamplingAssembler.assembleAll(
                        session.generationNetwork(),
                        session.networkResult().getEdgeResults(),
                        roadGenerator.getConfig());
                    session.recordProfileAssembleNanos(System.nanoTime() - profilesStarted);
                    session.setPendingRoadProfiles(roadProfiles);
                    session.setAggregationStep(RoadNetworkPreviewSession.AggregationStep.MERGE);
                    return false;
                }
                case MERGE -> {
                    long mergeStarted = System.nanoTime();
                    // 预览 MERGE 跳过终态验收；VALIDATE（隧道专项后）再权威执行，避免重复扫期望表。
                    RoadGenerationResult aggregate = aggregateNetworkResult(
                        session.generationNetwork(), session.networkResult(), false);
                    long mergeElapsed = System.nanoTime() - mergeStarted;
                    session.recordMergeTotalNanos(mergeElapsed);
                    if (session.frameDiagnostics() != null) {
                        session.frameDiagnostics().recordAggregationMerge(mergeElapsed);
                    }
                    session.setPendingAggregate(aggregate);
                    LOGGER.info(
                        "预览汇总合并完成 placements={} mergeEdgesMs={} mergeJunctionsMs={} seamMs={} clearMs={} sealMs={} railMs={} totalMs={}",
                        aggregate.placementRecords.size(),
                        aggregate.assembleMergeEdgesNanos / 1_000_000L,
                        aggregate.assembleMergeJunctionsNanos / 1_000_000L,
                        aggregate.assembleSeamNanos / 1_000_000L,
                        aggregate.assembleClearIntrudingFillNanos / 1_000_000L,
                        aggregate.assembleUnderpassSealNanos / 1_000_000L,
                        aggregate.assembleRailPassNanos / 1_000_000L,
                        mergeElapsed / 1_000_000L);
                    session.setAggregationStep(RoadNetworkPreviewSession.AggregationStep.VALIDATE);
                    return false;
                }
                case VALIDATE -> {
                    long validateStarted = System.nanoTime();
                    boolean done = tickPreviewSessionValidation(session, budgetNanos);
                    long validateElapsed = System.nanoTime() - validateStarted;
                    session.recordValidateTotalNanos(validateElapsed);
                    if (session.frameDiagnostics() != null) {
                        session.frameDiagnostics().recordValidationTick(validateElapsed);
                    }
                    return done;
                }
                case DONE -> {
                    return true;
                }
            }
        }
        return session.aggregationStep() == RoadNetworkPreviewSession.AggregationStep.DONE;
    }

    public PreviewResult completePreviewSession(RoadNetworkPreviewSession session) {
        if (session == null || !session.isValid()) {
            return emptyPreviewResult();
        }
        while (!tickPreviewSessionAggregation(session, Long.MAX_VALUE)) {
            // drain remaining aggregation steps synchronously
        }
        PreviewResult completed = session.completedPreview();
        return completed != null ? completed : emptyPreviewResult();
    }

    private void logGenerationSummary(NetworkGenerationResult networkResult, Map<String, Integer> nodeElevations) {
        LOGGER.info(
            "路网生成完成: {} 条边成功 / {} 总计, {} 失败, {} 跳过; {} 个路口, {} 个路口跳过（统一标高节点 {} 个）",
            networkResult.successEdgeCount(),
            networkResult.totalEdgeCount(),
            networkResult.getFailedEdgeIds().size(),
            networkResult.getSkippedEdgeIds().size(),
            networkResult.getJunctionResults().size(),
            networkResult.getSkippedJunctionIds().size(),
            nodeElevations.size());
    }

    /**
     * 连接任一边生成失败或跳过时，不单独生成路口（避免「路口在、连接道路没了」）。
     */
    public static boolean shouldGenerateJunction(RoadNode node, Set<String> failedEdgeIds) {
        return shouldGenerateJunction(node, failedEdgeIds, Set.of());
    }

    public static boolean shouldGenerateJunction(
            RoadNode node,
            Set<String> failedEdgeIds,
            Set<String> skippedEdgeIds) {
        if (node == null) {
            return true;
        }
        boolean checkFailed = failedEdgeIds != null && !failedEdgeIds.isEmpty();
        boolean checkSkipped = skippedEdgeIds != null && !skippedEdgeIds.isEmpty();
        if (!checkFailed && !checkSkipped) {
            return true;
        }
        for (String edgeId : node.getConnectedEdgeIds()) {
            if (checkFailed && failedEdgeIds.contains(edgeId)) {
                return false;
            }
            if (checkSkipped && skippedEdgeIds.contains(edgeId)) {
                return false;
            }
        }
        return true;
    }

    static boolean hasJunctionGenerationManifest(JunctionBlocks blocks) {
        if (blocks == null || blocks.validationManifest() == null) {
            return false;
        }
        String nodeId = blocks.validationManifest().nodeId();
        return nodeId != null && !nodeId.isBlank();
    }

    public PreviewResult generatePreview(RoadNetwork network, World world) {
        if (network == null || world == null) {
            return emptyPreviewResult();
        }
        return generatePreview(network, roadGenerator.createTerrainSampler(world));
    }

    /**
     * 无 World 的预览入口（基准 / Golden / 单元测试）。
     */
    public PreviewResult generatePreview(RoadNetwork network, TerrainSampler terrain) {
        return generatePreviewTimed(network, terrain).preview();
    }

    /**
     * 无 World 的带分阶段耗时统计的预览入口（供性能基准与诊断使用，不改变生成行为）。
     */
    public TimedPreviewResult generatePreviewTimed(RoadNetwork network, TerrainSampler terrain) {
        long totalStarted = System.nanoTime();
        RoadNetworkPreviewSession session = beginPreviewSession(network, terrain);
        if (!session.isValid()) {
            long totalNanos = System.nanoTime() - totalStarted;
            return new TimedPreviewResult(emptyPreviewResult(), session.stageTimings(totalNanos));
        }
        preparePreviewSession(session);
        runPreviewSessionToCompletion(session);
        PreviewResult preview = buildPreviewResult(session);
        long totalNanos = System.nanoTime() - totalStarted;
        return new TimedPreviewResult(preview, session.stageTimings(totalNanos));
    }

    /**
     * 轻量纵断面采样：同步派生中心线、决议节点标高并对每条边求解 profile，
     * 不执行横断面生成、土方、路口方块与 placement 聚合。
     */
    public ProfileSamplingResult calculateProfileSampling(RoadNetwork network, World world) {
        if (network == null || world == null) {
            return ProfileSamplingResult.empty();
        }
        return calculateProfileSampling(network, prepareTerrainForNetwork(network, world));
    }

    public ProfileSamplingResult calculateProfileSampling(RoadNetwork network, TerrainSampler terrain) {
        RoadNetworkPreviewSession session = beginPreviewSession(network, terrain);
        if (!session.isValid()) {
            return ProfileSamplingResult.empty();
        }
        preparePreviewSession(session);
        try (var ignored = session.stationingCache().activate()) {
            Map<String, Integer> nodeElevations = session.nodeElevations();
            RoadNetwork generationNetwork = session.generationNetwork();
            Set<String> blockedEdges = session.networkResult().getFailedEdgeIds();
            Map<String, RoadGenerationResult> edgeResults = new LinkedHashMap<>();
            for (RoadEdge edge : generationNetwork.getEdges().values()) {
                if (blockedEdges.contains(edge.getId())) {
                    continue;
                }
                RoadNode start = generationNetwork.getNode(edge.getStartNodeId());
                RoadNode end = generationNetwork.getNode(edge.getEndNodeId());
                if (start == null || end == null) {
                    continue;
                }
                RoadGenerationResult profile = roadGenerator.sampleEdgeProfile(
                    generationNetwork, edge, start, end, terrain, nodeElevations);
                if (profile != null && profile.hasProfileData()) {
                    edgeResults.put(edge.getId(), profile);
                }
            }
            if (edgeResults.isEmpty()) {
                return ProfileSamplingResult.empty();
            }
            Map<String, RoadProfileChartData> roadProfiles = RoadProfileSamplingAssembler.assembleAll(
                generationNetwork,
                edgeResults,
                roadGenerator.getConfig());
            LOGGER.info("纵断面采样完成: {} 条边, {} 条道路纵断面", edgeResults.size(), roadProfiles.size());
            return new ProfileSamplingResult(generationNetwork, edgeResults, nodeElevations, roadProfiles);
        }
    }

    private PreviewResult buildPreviewResult(RoadNetworkPreviewSession session) {
        while (!tickPreviewSessionAggregation(session, Long.MAX_VALUE)) {
            // sync path drains aggregation without per-frame budget
        }
        PreviewResult completed = session.completedPreview();
        return completed != null ? completed : emptyPreviewResult();
    }

    private static PreviewResult emptyPreviewResult() {
        NetworkGenerationResult empty = new NetworkGenerationResult();
        return new PreviewResult(
            null,
            new RoadGenerationResult(0),
            Map.of(),
            Map.of(),
            empty,
            Map.of());
    }

    public record PreviewResult(
            RoadNetwork profileNetwork,
            RoadGenerationResult aggregate,
            Map<String, RoadGenerationResult> edgeResults,
            Map<String, Integer> nodeElevations,
            NetworkGenerationResult networkResult,
            Map<String, RoadProfileChartData> roadProfiles) {
    }

    public record TimedPreviewResult(
            PreviewResult preview,
            RoadNetworkPreviewSession.StageTimings stageTimings) {
    }

    /** 仅纵断面采样结果，不含建造预览聚合。 */
    public record ProfileSamplingResult(
            RoadNetwork profileNetwork,
            Map<String, RoadGenerationResult> edgeResults,
            Map<String, Integer> nodeElevations,
            Map<String, RoadProfileChartData> roadProfiles) {

        public static ProfileSamplingResult empty() {
            return new ProfileSamplingResult(null, Map.of(), Map.of(), Map.of());
        }

        public boolean isEmpty() {
            return edgeResults.isEmpty();
        }
    }

    /**
     * Reconcile two-road and stack crossings on the generation working copy.
     * Returns {@link IntersectionResult#INCOMPLETE} when either pass reports ambiguity.
     */
    private static IntersectionResult reconcileCrossingsForGeneration(
            RoadNetwork network,
            com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken,
            com.plot.plugin.config.RoadSystemConfig config) {
        var cancel = cancellationToken != null
            ? cancellationToken
            : com.plot.plugin.road.async.RoadPreviewCancellationToken.none();
        cancel.throwIfCancelled();
        if (network == null) {
            return IntersectionResult.COMPLETE;
        }
        CrossingReconcileResult twoRoad = RoadCrossingReconciler.reconcileCrossingsDetailed(network, cancel, config);
        cancel.throwIfCancelled();
        RoadStackCrossingReconciler.StackCrossingReconcileResult stacks =
            RoadStackCrossingReconciler.reconcileStackCrossingsDetailed(network, config);
        if (twoRoad.result() == IntersectionResult.INCOMPLETE
                || twoRoad.hasAmbiguity()
                || stacks.result() == IntersectionResult.INCOMPLETE
                || stacks.hasAmbiguity()) {
            return IntersectionResult.INCOMPLETE;
        }
        return IntersectionResult.COMPLETE;
    }

    private void applyTunnelJunctionConnectivity(RoadNetworkPreviewSession session) {
        applyTunnelJunctionShellForNodes(session, null);
        applyTunnelJunctionConnectivityForNodes(session, null);
    }

    private void applyTunnelJunctionShellForNodes(
            RoadNetworkPreviewSession session,
            Set<String> onlyNodeIds) {
        if (session == null || !session.isPrepared()) {
            return;
        }
        // 圆角弧形侧墙/顶衬须在连通清障之前写入，避免只剩挖空而无壳。
        // 路口已生成时传入 elevationField，顶衬与圆角铺装共用同一路面基准。
        // BJG04: 经审计 TunnelJunctionShellPass 仅使用 previousBlockResolver 填充撤销占位字段，
        // 显式走 getPreviewUndoPlaceholderBlockIdAt（真实世界路径默认委托 getBlockIdAt，0-diff）。
        TunnelJunctionShellPass.apply(
            session.generationNetwork(),
            session.networkResult().getEdgeResults(),
            session.nodeElevations(),
            roadGenerator.getConfig(),
            roadGenerator.coordinateTransformer(),
            roadGenerator::estimateCanvasUnitsPerBlock,
            session.terrain(),
            roadGenerator::getBlockIdFromMaterial,
            roadGenerator.projectionHandler()::getPreviewUndoPlaceholderBlockIdAt,
            session.networkResult().getJunctionResults(),
            onlyNodeIds);
        session.recordMainThreadTunnelShellInvocation();
    }

    private void applyTunnelJunctionConnectivityForNodes(
            RoadNetworkPreviewSession session,
            Set<String> onlyNodeIds) {
        if (session == null || !session.isPrepared()) {
            return;
        }
        // BJG04: 经审计 TunnelJunctionConnectivityPass 仅使用 previousBlockResolver 填充撤销占位字段，
        // 显式走 getPreviewUndoPlaceholderBlockIdAt。
        TunnelJunctionConnectivityPass.apply(
            session.generationNetwork(),
            session.networkResult().getEdgeResults(),
            session.nodeElevations(),
            roadGenerator.getConfig(),
            roadGenerator.coordinateTransformer(),
            roadGenerator::estimateCanvasUnitsPerBlock,
            roadGenerator.projectionHandler()::getPreviewUndoPlaceholderBlockIdAt,
            session.networkResult().junctionReports,
            session.terrain(),
            onlyNodeIds,
            session.networkResult().getJunctionResults());
        session.recordMainThreadTunnelConnectivityInvocation();
    }

    /**
     * 分帧合并后校验：每帧处理若干路口；全部完成后写隧道终态与相邻纵断连续性。
     */
    boolean tickPreviewSessionValidation(RoadNetworkPreviewSession session, long budgetNanos) {
        if (session == null || !session.isValid()) {
            return true;
        }
        RoadNetwork profileNetwork = session.generationNetwork();
        NetworkGenerationResult networkResult = session.networkResult();
        RoadGenerationResult aggregate = session.pendingAggregate();
        if (aggregate == null) {
            aggregate = aggregateNetworkResult(profileNetwork, networkResult);
            session.setPendingAggregate(aggregate);
        }
        // FVB10: do not build FinalPlacementIndex before overburden strip — strip mutates placements.
        if (!session.overburdenStripComplete() && session.validationJunctionIndex() == 0
                && session.validationFinalIndex() == null) {
            session.setOverburdenStripComplete(false);
        }
        List<RoadNode> junctions = session.junctionNodes();
        Set<String> skipped = networkResult.getSkippedJunctionIds();
        long started = System.nanoTime();
        int processed = 0;

        // Phase A: strip unauthorized overburden for all junctions before shared index rebuild.
        if (!session.overburdenStripComplete()) {
            // FVD06: one clearance-permission index for the entire strip phase.
            if (session.sharedClearancePermissions() == null) {
                session.setSharedClearancePermissions(
                    JunctionProtectedOverburdenValidator.ClearancePermissions.build(aggregate));
            }
            while (session.validationJunctionIndex() < junctions.size()) {
                if (processed > 0 && System.nanoTime() - started >= budgetNanos) {
                    return false;
                }
                RoadNode node = junctions.get(session.validationJunctionIndex());
                session.setValidationJunctionIndex(session.validationJunctionIndex() + 1);
                processed++;
                if (node == null || node.getDegree() < 3 || skipped.contains(node.getId())) {
                    continue;
                }
                JunctionBlocks junctionBlocks = networkResult.getJunctionResults().get(node.getId());
                if (junctionBlocks == null) {
                    continue;
                }
                int stripped = JunctionProtectedOverburdenValidator.stripUnauthorizedOverburdenAir(
                    junctionBlocks, aggregate, session.sharedClearancePermissions());
                if (stripped > 0) {
                    LOGGER.info(
                        "路口 {} 已剔除封闭洞顶以上非法覆土空气 {} 格",
                        node.getId(),
                        stripped);
                }
            }
            // Strip mutates placements/clearance; rebuild permission index once before acceptance.
            session.setSharedClearancePermissions(
                JunctionProtectedOverburdenValidator.ClearancePermissions.build(aggregate));
            // One shared final index after all construction repairs in this VALIDATE strip pass.
            session.setValidationFinalIndex(FinalPlacementIndex.build(aggregate));
            session.setValidationJunctionIndex(0);
            session.setOverburdenStripComplete(true);
            if (System.nanoTime() - started >= budgetNanos) {
                return false;
            }
        }

        FinalPlacementIndex finalIndex = session.validationFinalIndex();
        if (finalIndex == null) {
            finalIndex = FinalPlacementIndex.build(aggregate);
            session.setValidationFinalIndex(finalIndex);
        }
        PlacementRecordColumnIndex index = session.validationColumnIndex();
        while (session.validationJunctionIndex() < junctions.size()) {
            if (processed > 0 && System.nanoTime() - started >= budgetNanos) {
                return false;
            }
            RoadNode node = junctions.get(session.validationJunctionIndex());
            session.setValidationJunctionIndex(session.validationJunctionIndex() + 1);
            processed++;
            if (node == null || node.getDegree() < 3) {
                continue;
            }
            // Explicit skip already marks partial failure; do not double-count as integrity gap.
            if (skipped.contains(node.getId())) {
                continue;
            }
            validateOneJunctionPostMerge(
                node, networkResult, aggregate, index, finalIndex, session.terrain(),
                session.sharedClearancePermissions());
        }
        // 预览 MERGE 已跳过终态验收；此处记录 VALIDATE 真实耗时（隧道专项 + 索引 + 路面汇总）。
        long acceptanceStarted = System.nanoTime();
        TunnelFinalVoxelValidator.applyReportToResult(
            aggregate, TunnelFinalVoxelValidator.validate(aggregate, session.terrain()));
        // Tunnel specialist updates counts only — reuse post-strip index (FVB10).
        FinalPlacementAcceptanceValidator.Report acceptance =
            FinalPlacementAcceptanceValidator.applyToAggregate(aggregate, finalIndex);
        aggregate.assembleAcceptanceNanos = System.nanoTime() - acceptanceStarted;
        networkResult.recordFinalPlacementAcceptance(acceptance, aggregate, session.terrain());
        networkResult.recordAdjacentJunctionProfileViolations(
            AdjacentJunctionProfileContinuity.find(
                profileNetwork,
                networkResult.getNodeElevations(),
                roadGenerator.getConfig()));
        session.setCompletedPreview(new PreviewResult(
            profileNetwork,
            aggregate,
            networkResult.getEdgeResults(),
            networkResult.getNodeElevations(),
            networkResult,
            session.pendingRoadProfiles()));
        session.setAggregationStep(RoadNetworkPreviewSession.AggregationStep.DONE);
        return true;
    }

    private void validateOneJunctionPostMerge(
            RoadNode node,
            NetworkGenerationResult networkResult,
            RoadGenerationResult aggregate,
            PlacementRecordColumnIndex index,
            FinalPlacementIndex finalIndex,
            TerrainSampler terrain,
            JunctionProtectedOverburdenValidator.ClearancePermissions sharedPermissions) {
        JunctionBlocks junctionBlocks =
            networkResult.getJunctionResults().get(node.getId());
        if (junctionBlocks == null || junctionBlocks.validationManifest() == null) {
            networkResult.recordMissingJunctionValidation(
                node.getId(),
                "expected junction has no generation/validation result");
            return;
        }

        JunctionFinalVoxelValidator.PostMergeReport postMerge =
            JunctionFinalVoxelValidator.validateNode(
                junctionBlocks.validationManifest(),
                aggregate,
                index,
                finalIndex,
                roadGenerator.coordinateTransformer(),
                terrain);
        networkResult.mergeJunctionReport(JunctionConstructionReport.empty(node.getId()).withPostMerge(
            postMerge.missingSurfaceColumns(),
            postMerge.surfaceSemanticMismatches(),
            postMerge.protectedLosses(),
            postMerge.disconnectedTunnelComponents(),
            postMerge.crossLayerLeaks(),
            postMerge.surfaceYMismatches(),
            postMerge.undesignedProtrusions()));
        networkResult.publishJunctionPostMergeDiagnostics(
            networkResult.getJunctionReports().get(node.getId()));

        JunctionProtectedOverburdenValidator.Metrics overburden =
            JunctionProtectedOverburdenValidator.evaluate(
                junctionBlocks, aggregate, terrain, index, finalIndex, sharedPermissions);
        if (overburden.protectedOverburdenAirCount() > 0
                || overburden.unexpectedSurfaceElevationCount() > 0
                || overburden.missingAuthorizedLiningCount() > 0
                || overburden.clearanceDesignConflictCount() > 0) {
            networkResult.recordProtectedOverburdenViolation(
                node.getId(),
                "overburdenAir=" + overburden.protectedOverburdenAirCount()
                    + " elevationMismatch=" + overburden.unexpectedSurfaceElevationCount()
                    + " missingLining=" + overburden.missingAuthorizedLiningCount()
                    + " clearanceDesignConflict=" + overburden.clearanceDesignConflictCount());
        }
    }

    private RoadGenerationResult aggregateNetworkResult(
            RoadNetwork network,
            NetworkGenerationResult networkResult) {
        return aggregateNetworkResult(network, networkResult, true);
    }

    private RoadGenerationResult aggregateNetworkResult(
            RoadNetwork network,
            NetworkGenerationResult networkResult,
            boolean runFinalAcceptance) {
        return RoadGenerationResultAssembler.aggregateNetwork(
            network,
            networkResult.getEdgeResults().values(),
            networkResult.getJunctionResults(),
            roadGenerator.pipelineHost(),
            runFinalAcceptance);
    }

    private static volatile IClientWorldAccess clientWorldAccess = IClientWorldAccess.unavailable();

    /** 由插件生命周期安装 {@link IClientWorldAccess}，避免直接依赖 MinecraftClient。 */
    public static void installClientWorldAccess(IClientWorldAccess access) {
        clientWorldAccess = access != null ? access : IClientWorldAccess.unavailable();
        RoadCorridorTerrainPrefetch.installClientWorldAccess(clientWorldAccess);
    }

    /**
     * 获取客户端世界实例（经 {@link IClientWorldAccess}）。
     */
    public static World getClientWorld() {
        return clientWorldAccess.currentWorld();
    }
}
