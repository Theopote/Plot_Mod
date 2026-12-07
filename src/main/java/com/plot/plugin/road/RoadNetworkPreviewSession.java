package com.plot.plugin.road;

import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.road.manager.RoadNetworkPreviewJob;
import com.plot.plugin.road.model.RoadEdge;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.model.RoadNode;
import com.plot.plugin.road.pipeline.corridor.FinalPlacementIndex;
import com.plot.plugin.road.pipeline.corridor.JunctionProtectedOverburdenValidator.ClearancePermissions;
import com.plot.plugin.road.pipeline.corridor.PlacementRecordColumnIndex;
import com.plot.plugin.road.profile.RoadProfileChartData;
import com.plot.plugin.road.solid.RoadGenerationResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 路网预览分帧会话：在快照网络上增量生成边与路口，供 {@link RoadNetworkPreviewJob} 按帧推进。
 */
public final class RoadNetworkPreviewSession {

    /** 汇总阶段子步进：每帧推进一档，避免边/路口完成后单帧卡死。 */
    public enum AggregationStep {
        PENDING,
        PROFILES,
        MERGE,
        VALIDATE,
        DONE
    }

    private final RoadNetwork sourceNetwork;
    private final RoadNetwork generationNetwork;
    private final long terrainEpoch;
    private final long worldSessionNonce;
    private final String incrementalWorldSessionKey;
    private long incrementalCacheClearEpoch = -1L;
    private final java.util.Map<String, com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache.EdgeCacheKey> edgeCacheKeys =
        new java.util.HashMap<>();
    private final com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache.SessionKeyContext incrementalKeyContext =
        new com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache.SessionKeyContext();

    com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache.SessionKeyContext incrementalKeyContext() {
        return incrementalKeyContext;
    }
    private final com.plot.plugin.road.station.RoadStationingReadCache stationingCache;
    private final RoadNetworkGenerator.NetworkGenerationResult networkResult;
    private final TerrainSampler terrain;
    private final List<RoadEdge> edges;
    private final List<RoadNode> junctionNodes;
    private int edgeIndex;
    private int junctionIndex;
    private boolean prepared;
    private int prepareInvocationCount;
    private boolean preparedInBackground;
    private boolean edgesGeneratedInBackground;
    private boolean junctionsGeneratedInBackground;
    private int junctionGenerationInvocationCount;
    private boolean tunnelConnectivityApplied;
    private boolean tunnelConnectivityAppliedInBackground;
    private int tunnelShellInvocationCount;
    private int tunnelConnectivityInvocationCount;
    /** 0=壳层分帧，1=连通分帧，2=完成。 */
    private int tunnelPassStage;
    private int tunnelShellIndex;
    private int tunnelConnectivityIndex;
    /** 合并后校验的路口游标。 */
    private int validationJunctionIndex;
    /** VALIDATE 子阶段：先集中覆土修复，再建共享终态索引，再逐路口验收。 */
    private boolean overburdenStripComplete;
    /** FVD06: shared once for the whole strip pass; rebuilt once before acceptance. */
    private ClearancePermissions sharedClearancePermissions;
    private PlacementRecordColumnIndex validationColumnIndex;
    private FinalPlacementIndex validationFinalIndex;
    private AggregationStep aggregationStep = AggregationStep.PENDING;
    private Map<String, RoadProfileChartData> pendingRoadProfiles = Map.of();
    private RoadGenerationResult pendingAggregate;
    private RoadNetworkGenerator.PreviewResult completedPreview;
    private com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken =
        com.plot.plugin.road.async.RoadPreviewCancellationToken.none();
    private com.plot.plugin.road.async.RoadPreviewFrameDiagnostics frameDiagnostics;
    private long beginSessionNanos;
    private long prepareSessionNanos;
    private long edgeGenerationNanos;
    private long junctionGenerationNanos;
    private long tunnelConnectivityNanos;
    private long profileAssembleNanos;
    private long mergeTotalNanos;
    private long validateTotalNanos;

    /**
     * 预览各阶段真实耗时分解（纳秒）。
     * <p>
     * 顶层 8 个阶段（begin / prepare / edges / junctions / tunnelConnectivity / profileAssemble /
     * mergeTotal / validateTotal）互不重叠，不重复统计父阶段与子阶段；
     * merge 子阶段与 validateAcceptance 仅作为对应父阶段的内部细项展示。
     */
    public record StageTimings(
            long totalPreviewNanos,
            long beginSessionNanos,
            long prepareSessionNanos,
            long edgeGenerationNanos,
            long junctionGenerationNanos,
            long tunnelConnectivityNanos,
            long profileAssembleNanos,
            long mergeTotalNanos,
            long validateTotalNanos,
            long mergeEdgesNanos,
            long mergeJunctionsNanos,
            long mergeSeamNanos,
            long mergeClearIntrudingFillNanos,
            long mergeUnderpassSealNanos,
            long mergeRailPassNanos,
            long validateAcceptanceNanos) {

        public static StageTimings empty() {
            return new StageTimings(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }

        /** 顶层互斥阶段总和（不含父阶段 totalPreviewNanos，不含 merge/validate 内部子阶段）。 */
        public long topLevelStageSumNanos() {
            return beginSessionNanos
                + prepareSessionNanos
                + edgeGenerationNanos
                + junctionGenerationNanos
                + tunnelConnectivityNanos
                + profileAssembleNanos
                + mergeTotalNanos
                + validateTotalNanos;
        }

        /** mergeTotalNanos 内部子阶段之和。 */
        public long mergeSubStageSumNanos() {
            return mergeEdgesNanos
                + mergeJunctionsNanos
                + mergeSeamNanos
                + mergeClearIntrudingFillNanos
                + mergeUnderpassSealNanos
                + mergeRailPassNanos;
        }
    }

    RoadNetworkPreviewSession(
            RoadNetwork sourceNetwork,
            RoadNetwork generationNetwork,
            RoadNetworkGenerator.NetworkGenerationResult networkResult,
            TerrainSampler terrain,
            List<RoadEdge> edges,
            List<RoadNode> junctionNodes) {
        this.sourceNetwork = sourceNetwork;
        this.generationNetwork = generationNetwork;
        this.terrainEpoch = com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch.worldTerrainEpoch();
        this.worldSessionNonce = com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch.worldSessionNonce();
        // IGB05: 严禁把空世界身份拼接 nonce 伪装成有效会话键；仅在纯 headless 无世界访问器且地形自带稳定身份时授予合成键
        if (com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch.hasInstalledClientWorldAccess()) {
            this.incrementalWorldSessionKey =
                com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch.currentWorldSessionKey();
        } else if (terrain != null && terrain.incrementalCacheTerrainIdentity() != null
                && !terrain.incrementalCacheTerrainIdentity().isBlank()) {
            this.incrementalWorldSessionKey = "headless#s" + this.worldSessionNonce;
        } else {
            this.incrementalWorldSessionKey = "";
        }
        this.stationingCache = new com.plot.plugin.road.station.RoadStationingReadCache(generationNetwork);
        this.networkResult = networkResult;
        this.terrain = terrain;
        this.edges = edges;
        this.junctionNodes = junctionNodes;
    }

    static RoadNetworkPreviewSession empty(RoadNetwork sourceNetwork) {
        return new RoadNetworkPreviewSession(
            sourceNetwork,
            null,
            new RoadNetworkGenerator.NetworkGenerationResult(),
            null,
            List.of(),
            List.of());
    }

    public boolean isValid() {
        return generationNetwork != null && terrain != null && !edges.isEmpty();
    }

    public RoadNetwork sourceNetwork() {
        return sourceNetwork;
    }

    /** TCA01: 会话创建时捕获的世界地形世代。 */
    public long terrainEpoch() {
        return terrainEpoch;
    }

    public long worldSessionNonce() {
        return worldSessionNonce;
    }

    public String incrementalWorldSessionKey() {
        return incrementalWorldSessionKey;
    }

    /** IGB05: 校验会话启动时捕获的地形世代与世界会话序号是否仍有效（防止旧采样器写入新世代缓存）。 */
    public boolean isTerrainSessionStillValid() {
        return com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch.worldTerrainEpoch() == terrainEpoch
            && com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch.worldSessionNonce() == worldSessionNonce;
    }

    public void bindIncrementalCacheClearEpoch(long clearEpoch) {
        this.incrementalCacheClearEpoch = clearEpoch;
    }

    public long incrementalCacheClearEpoch() {
        return incrementalCacheClearEpoch;
    }

    public void bindCancellationToken(com.plot.plugin.road.async.RoadPreviewCancellationToken token) {
        this.cancellationToken = token != null
            ? token
            : com.plot.plugin.road.async.RoadPreviewCancellationToken.none();
    }

    public boolean isCancelled() {
        return cancellationToken.isCancelled();
    }

    com.plot.plugin.road.async.RoadPreviewCancellationToken cancellationToken() {
        return cancellationToken;
    }

    public void bindFrameDiagnostics(com.plot.plugin.road.async.RoadPreviewFrameDiagnostics diagnostics) {
        this.frameDiagnostics = diagnostics;
    }

    public com.plot.plugin.road.async.RoadPreviewFrameDiagnostics frameDiagnostics() {
        return frameDiagnostics;
    }

    /** APA07: 取消后立即释放不再使用的中间汇总结果与索引，避免旧会话滞留大对象。 */
    public void releaseIntermediateResults() {
        this.pendingAggregate = null;
        this.pendingRoadProfiles = Map.of();
        this.completedPreview = null;
        this.validationColumnIndex = null;
        this.validationFinalIndex = null;
        this.sharedClearancePermissions = null;
        this.edgeCacheKeys.clear();
    }

    boolean isIncrementalCacheClearEpochValid(long currentClearEpoch) {
        return incrementalCacheClearEpoch < 0L || incrementalCacheClearEpoch == currentClearEpoch;
    }

    void recordEdgeCacheKey(
            String edgeId,
            com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache.EdgeCacheKey key) {
        if (edgeId != null && key != null) {
            edgeCacheKeys.put(edgeId, key);
        }
    }

    java.util.Map<String, com.plot.plugin.road.pipeline.RoadIncrementalGenerationCache.EdgeCacheKey> edgeCacheKeys() {
        return edgeCacheKeys;
    }

    com.plot.plugin.road.station.RoadStationingReadCache stationingCache() {
        return stationingCache;
    }

    RoadNetwork generationNetwork() {
        return generationNetwork;
    }

    RoadNetworkGenerator.NetworkGenerationResult networkResult() {
        return networkResult;
    }

    TerrainSampler terrain() {
        return terrain;
    }

    Map<String, Integer> nodeElevations() {
        return networkResult.getNodeElevations();
    }

    public boolean isPrepared() {
        return prepared;
    }

    public int prepareInvocationCount() {
        return prepareInvocationCount;
    }

    public boolean isPreparedInBackground() {
        return preparedInBackground;
    }

    public boolean areEdgesGeneratedInBackground() {
        return edgesGeneratedInBackground;
    }

    void markEdgesGeneratedInBackground() {
        edgesGeneratedInBackground = true;
    }

    public boolean areJunctionsGeneratedInBackground() {
        return junctionsGeneratedInBackground;
    }

    public int junctionGenerationInvocationCount() {
        return junctionGenerationInvocationCount;
    }

    void markJunctionsGeneratedInBackground() {
        junctionsGeneratedInBackground = true;
        junctionGenerationInvocationCount++;
    }

    void recordMainThreadJunctionTickInvocation() {
        junctionGenerationInvocationCount++;
    }

    List<RoadEdge> orderedEdgesSnapshot() {
        return List.copyOf(edges);
    }

    void markPrepared() {
        prepared = true;
        prepareInvocationCount++;
    }

    void markPreparedFromBackground() {
        prepared = true;
        preparedInBackground = true;
        prepareInvocationCount++;
    }

    public boolean isTunnelConnectivityApplied() {
        return tunnelConnectivityApplied;
    }

    public boolean isTunnelConnectivityAppliedInBackground() {
        return tunnelConnectivityAppliedInBackground;
    }

    public int tunnelShellInvocationCount() {
        return tunnelShellInvocationCount;
    }

    public int tunnelConnectivityInvocationCount() {
        return tunnelConnectivityInvocationCount;
    }

    void recordMainThreadTunnelShellInvocation() {
        tunnelShellInvocationCount++;
    }

    void recordMainThreadTunnelConnectivityInvocation() {
        tunnelConnectivityInvocationCount++;
    }

    void markTunnelConnectivityApplied() {
        tunnelConnectivityApplied = true;
        tunnelPassStage = 2;
    }

    void markTunnelConnectivityAppliedFromBackground() {
        tunnelConnectivityApplied = true;
        tunnelConnectivityAppliedInBackground = true;
        tunnelPassStage = 2;
        tunnelShellIndex = junctionNodes.size();
        tunnelConnectivityIndex = junctionNodes.size();
        tunnelShellInvocationCount++;
        tunnelConnectivityInvocationCount++;
    }

    int tunnelPassStage() {
        return tunnelPassStage;
    }

    void setTunnelPassStage(int tunnelPassStage) {
        this.tunnelPassStage = Math.max(0, tunnelPassStage);
    }

    int tunnelShellIndex() {
        return tunnelShellIndex;
    }

    void setTunnelShellIndex(int tunnelShellIndex) {
        this.tunnelShellIndex = Math.max(0, tunnelShellIndex);
    }

    int tunnelConnectivityIndex() {
        return tunnelConnectivityIndex;
    }

    void setTunnelConnectivityIndex(int tunnelConnectivityIndex) {
        this.tunnelConnectivityIndex = Math.max(0, tunnelConnectivityIndex);
    }

    List<RoadNode> junctionNodes() {
        return Collections.unmodifiableList(junctionNodes);
    }

    public boolean hasJunctionNodes() {
        return !junctionNodes.isEmpty();
    }

    int validationJunctionIndex() {
        return validationJunctionIndex;
    }

    void setValidationJunctionIndex(int validationJunctionIndex) {
        this.validationJunctionIndex = Math.max(0, validationJunctionIndex);
    }

    boolean overburdenStripComplete() {
        return overburdenStripComplete;
    }

    void setOverburdenStripComplete(boolean overburdenStripComplete) {
        this.overburdenStripComplete = overburdenStripComplete;
    }

    ClearancePermissions sharedClearancePermissions() {
        return sharedClearancePermissions;
    }

    void setSharedClearancePermissions(ClearancePermissions sharedClearancePermissions) {
        this.sharedClearancePermissions = sharedClearancePermissions;
    }

    PlacementRecordColumnIndex validationColumnIndex() {
        return validationColumnIndex;
    }

    FinalPlacementIndex validationFinalIndex() {
        return validationFinalIndex;
    }

    void setValidationFinalIndex(FinalPlacementIndex validationFinalIndex) {
        this.validationFinalIndex = validationFinalIndex;
        this.validationColumnIndex = validationFinalIndex != null
            ? validationFinalIndex.placements()
            : null;
    }

    /** 壳层+连通各扫一遍路口队列。 */
    public int tunnelConnectivityWorkUnits() {
        return Math.max(1, junctionNodes.size() * 2);
    }

    public int processedTunnelConnectivityWorkUnits() {
        if (tunnelConnectivityApplied || tunnelPassStage >= 2) {
            return tunnelConnectivityWorkUnits();
        }
        int shellDone = Math.min(junctionNodes.size(), tunnelShellIndex);
        int connectDone = tunnelPassStage >= 1
            ? Math.min(junctionNodes.size(), tunnelConnectivityIndex)
            : 0;
        return shellDone + connectDone;
    }

    public int validationWorkUnits() {
        // Strip pass + check pass over the junction queue.
        return Math.max(1, junctionNodes.size() * 2);
    }

    public int processedValidationWorkUnits() {
        if (aggregationStep == AggregationStep.DONE) {
            return validationWorkUnits();
        }
        if (aggregationStep != AggregationStep.VALIDATE) {
            return 0;
        }
        int half = Math.max(1, junctionNodes.size());
        if (!overburdenStripComplete) {
            return Math.min(half, validationJunctionIndex);
        }
        return half + Math.min(half, validationJunctionIndex);
    }

    public AggregationStep aggregationStep() {
        return aggregationStep;
    }

    void setAggregationStep(AggregationStep aggregationStep) {
        this.aggregationStep = aggregationStep == null ? AggregationStep.PENDING : aggregationStep;
    }

    Map<String, RoadProfileChartData> pendingRoadProfiles() {
        return pendingRoadProfiles;
    }

    void setPendingRoadProfiles(Map<String, RoadProfileChartData> pendingRoadProfiles) {
        this.pendingRoadProfiles = pendingRoadProfiles == null ? Map.of() : pendingRoadProfiles;
    }

    RoadGenerationResult pendingAggregate() {
        return pendingAggregate;
    }

    void setPendingAggregate(RoadGenerationResult pendingAggregate) {
        this.pendingAggregate = pendingAggregate;
    }

    public RoadNetworkGenerator.PreviewResult completedPreview() {
        return completedPreview;
    }

    void setCompletedPreview(RoadNetworkGenerator.PreviewResult completedPreview) {
        this.completedPreview = completedPreview;
    }

    void recordBeginSessionNanos(long nanos) {
        this.beginSessionNanos += Math.max(0L, nanos);
    }

    void recordPrepareSessionNanos(long nanos) {
        this.prepareSessionNanos += Math.max(0L, nanos);
    }

    void recordEdgeGenerationNanos(long nanos) {
        this.edgeGenerationNanos += Math.max(0L, nanos);
    }

    void recordJunctionGenerationNanos(long nanos) {
        this.junctionGenerationNanos += Math.max(0L, nanos);
    }

    void recordTunnelConnectivityNanos(long nanos) {
        this.tunnelConnectivityNanos += Math.max(0L, nanos);
    }

    void recordProfileAssembleNanos(long nanos) {
        this.profileAssembleNanos += Math.max(0L, nanos);
    }

    void recordMergeTotalNanos(long nanos) {
        this.mergeTotalNanos += Math.max(0L, nanos);
    }

    void recordValidateTotalNanos(long nanos) {
        this.validateTotalNanos += Math.max(0L, nanos);
    }

    public StageTimings stageTimings() {
        return stageTimings(beginSessionNanos
            + prepareSessionNanos
            + edgeGenerationNanos
            + junctionGenerationNanos
            + tunnelConnectivityNanos
            + profileAssembleNanos
            + mergeTotalNanos
            + validateTotalNanos);
    }

    public StageTimings stageTimings(long totalPreviewNanos) {
        RoadGenerationResult aggregate = completedPreview != null
            ? completedPreview.aggregate()
            : pendingAggregate;
        long mergeEdges = aggregate != null ? aggregate.assembleMergeEdgesNanos : 0L;
        long mergeJunctions = aggregate != null ? aggregate.assembleMergeJunctionsNanos : 0L;
        long mergeSeam = aggregate != null ? aggregate.assembleSeamNanos : 0L;
        long mergeClear = aggregate != null ? aggregate.assembleClearIntrudingFillNanos : 0L;
        long mergeSeal = aggregate != null ? aggregate.assembleUnderpassSealNanos : 0L;
        long mergeRail = aggregate != null ? aggregate.assembleRailPassNanos : 0L;
        long validateAcceptance = aggregate != null ? aggregate.assembleAcceptanceNanos : 0L;
        return new StageTimings(
            Math.max(0L, totalPreviewNanos),
            beginSessionNanos,
            prepareSessionNanos,
            edgeGenerationNanos,
            junctionGenerationNanos,
            tunnelConnectivityNanos,
            profileAssembleNanos,
            mergeTotalNanos,
            validateTotalNanos,
            mergeEdges,
            mergeJunctions,
            mergeSeam,
            mergeClear,
            mergeSeal,
            mergeRail,
            validateAcceptance);
    }

    public int totalWorkUnits() {
        return edges.size() + junctionNodes.size();
    }

    public int processedWorkUnits() {
        return Math.min(totalWorkUnits(), edgeIndex + junctionIndex);
    }

    /** 汇总子步进：profiles + merge + 分帧校验路口数。 */
    public int aggregationWorkUnits() {
        return 2 + validationWorkUnits();
    }

    public int processedAggregationWorkUnits() {
        return switch (aggregationStep) {
            case PENDING, PROFILES -> 0;
            case MERGE -> 1;
            case VALIDATE -> 2 + processedValidationWorkUnits();
            case DONE -> aggregationWorkUnits();
        };
    }

    public boolean hasMoreEdges() {
        return edgeIndex < edges.size();
    }

    public boolean hasMoreJunctions() {
        return junctionIndex < junctionNodes.size();
    }

    List<RoadEdge> edgeBatch(int maxEdges) {
        if (!hasMoreEdges() || maxEdges <= 0) {
            return List.of();
        }
        int end = Math.min(edges.size(), edgeIndex + maxEdges);
        return Collections.unmodifiableList(edges.subList(edgeIndex, end));
    }

    void advanceEdges(int count) {
        edgeIndex = Math.min(edges.size(), edgeIndex + Math.max(0, count));
    }

    List<RoadNode> junctionBatch(int maxJunctions) {
        if (!hasMoreJunctions() || maxJunctions <= 0) {
            return List.of();
        }
        int end = Math.min(junctionNodes.size(), junctionIndex + maxJunctions);
        return Collections.unmodifiableList(junctionNodes.subList(junctionIndex, end));
    }

    void advanceJunctions(int count) {
        junctionIndex = Math.min(junctionNodes.size(), junctionIndex + Math.max(0, count));
    }

    static List<RoadNode> collectJunctionNodes(RoadNetwork network) {
        List<RoadNode> junctions = new ArrayList<>();
        for (RoadNode node : network.getNodes().values()) {
            if (node.getDegree() >= 3) {
                junctions.add(node);
            }
        }
        return junctions;
    }
}
