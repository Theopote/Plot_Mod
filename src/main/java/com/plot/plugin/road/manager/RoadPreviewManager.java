package com.plot.plugin.road.manager;

import com.plot.api.world.GhostBlockOwners;
import com.plot.core.command.BlockRecord;
import com.plot.core.command.commands.GenerateRoadCommand;
import com.plot.core.context.PluginContext;
import com.plot.plugin.road.solid.RoadGenerationResult;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.RoadNetworkEngineeringValidator;
import com.plot.plugin.road.RoadNetworkValidationReport;
import com.plot.plugin.road.validation.RoadElevationBoundsResolver;
import com.plot.plugin.road.vertical.RoadElevationBounds;
import com.plot.plugin.road.RoadPlacementVisibility;
import com.plot.plugin.road.async.RoadPreviewAsyncExecutor;
import com.plot.plugin.road.async.RoadPreviewFrameDiagnostics;
import com.plot.plugin.road.async.RoadPreviewRequest;
import com.plot.plugin.road.async.RoadPreviewRequestValidity;
import com.plot.plugin.road.model.Road;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.profile.RoadProfileChartData;
import com.plot.api.world.ICoordinateService;
import com.plot.plugin.road.profile.terrain.RoadTerrainProfileCache;
import com.plot.plugin.road.profile.terrain.RoadTerrainProfileData;
import com.plot.plugin.road.profile.terrain.RoadTerrainProfileSampler;
import com.plot.plugin.road.profile.terrain.RoadTerrainProfileSamplingJob;
import com.plot.plugin.road.profile.terrain.TerrainProfileKey;
import com.plot.plugin.road.station.RoadStationing;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.road.terrain.RoadWorldTerrainProbe;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotIdentity;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness;
import com.plot.utils.PlotI18n;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * 道路预览、虚影投影与世界落地。
 */
public final class RoadPreviewManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/RoadPreview");
    /** 每帧上传的幽灵方块数上限；再受 {@link #GHOST_UPLOAD_BUDGET_NANOS} 约束。 */
    static final int GHOST_BLOCKS_PER_TICK = 2_500;
    /** 幽灵上传每帧时间预算，避免投影阶段把 FPS 打到 1。 */
    static final long GHOST_UPLOAD_BUDGET_NANOS = 6_000_000L;

    private final RoadProjectStatus status;
    private final PluginContext host;
    private RoadNetworkGenerator networkGenerator;
    private RoadGenerationResult lastGenerationResult;
    private RoadNetwork previewNetwork;
    private List<Map.Entry<net.minecraft.util.math.BlockPos, String>> pendingGhostUpload;
    private List<Map<net.minecraft.util.math.BlockPos, String>> pendingPrebuiltGhostBatches;
    private int pendingPrebuiltGhostBatchIndex;
    private int pendingGhostUploadIndex;
    private int pendingGhostUploadTotal;
    private boolean pendingGhostClear;
    /** G44-04: 当前分批上传幽灵方块绑定的原始请求序号，防止任何过期批次继续提交。 */
    private long pendingGhostRequestSeq = 0L;
    private RoadNetwork lastProfileNetwork;
    private Map<String, RoadGenerationResult> lastEdgeResults = Collections.emptyMap();
    private Map<String, Integer> lastNodeElevations = Collections.emptyMap();
    private Map<String, RoadProfileChartData> lastRoadProfiles = Collections.emptyMap();
    private final RoadTerrainProfileCache terrainProfileCache = new RoadTerrainProfileCache();
    private RoadTerrainProfileSamplingJob terrainProfileJob;
    /** 用户「读取/更新地形」批量队列：当前任务完成后依次启动。 */
    private final ArrayDeque<String> pendingTerrainRoadIds = new ArrayDeque<>();
    private RoadNetwork pendingTerrainNetwork;
    private boolean pendingTerrainForce;
    private int terrainBatchTotal;
    private int terrainBatchCompleted;
    /** 概览合成图表缓存：避免每帧 withTerrainGround 重算。 */
    private final Map<String, OverviewChartCacheEntry> overviewChartCache = new LinkedHashMap<>();
    /** 已自动请求过的 TerrainProfileKey 编码；同键不重复自动读，失败也不每帧重试。 */
    private final Set<String> autoTerrainRequestTokens = new HashSet<>();
    private RoadNetworkGenerator.NetworkGenerationResult lastNetworkGenerationResult;
    private long terrainRevision = 0L;
    private boolean previewNeedsRecalc = false;
    private RoadNetworkPreviewJob previewJob;
    /** APB03 / APB04: 单后台有界执行器（统一请求序号源）、真实项目身份与路网编辑版本号。 */
    private final RoadPreviewAsyncExecutor previewAsyncExecutor =
        new RoadPreviewAsyncExecutor("Plot-RoadPreview-Worker");
    /** BGE01: 跨请求地形快照内存重叠追踪与总预算保护。 */
    private final com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator.CrossRequestBudgetTracker
        terrainBudgetTracker =
            new com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator.CrossRequestBudgetTracker();
    private String activeProjectId = "default";
    private long networkEditVersion = 0L;
    private RoadPreviewRequest activePreviewRequest;
    private RoadPreviewRequest lastPublishedPreviewRequest;
    private RoadPreviewFrameDiagnostics activeGhostDiagnostics;
    private RoadPreviewFrameDiagnostics.Snapshot lastPreviewDiagnostics;
    private long lastPreviewTerrainFingerprint = 0L;
    /** 道路几何指纹（节点/中心线）；仅几何变化时不冲刷世界地形世代。 */
    private long lastRoadGeometryFingerprint = 0L;
    /** 沿走廊中心线站的地表指纹；中段改地形也会变。 */
    private long lastWorldTerrainSampleFingerprint = 0L;
    /** LRB01: 按世界区块记录的上次地表指纹，用于区分局部已确认修改与未受影响区域的未知变更。 */
    private Map<Long, Long> lastWorldTerrainSurfaceByChunk = Map.of();
    private String previewWorldKey = "";
    /** TCA01: 最近一次已完成预览对应的世界地形世代，用于建造前强校验。 */
    private long previewWorldTerrainEpoch = 0L;
    /** TCB03: 上次已消费的局部方块失效计数，用于区分已确认局部修改与未知探针变化。 */
    private long lastSeenLocalInvalidationCount = 0L;
    /** 地形预取完成后需用服务端快照重刷的路网（轻量纵断面）。 */
    private RoadNetwork pendingTerrainPrefetchRefresh;
    /** 完整预览在缓存未就绪时启动；预取完成后提示重新计算。与轻量采样独立。 */
    private boolean pendingFullPreviewTerrainRefresh;
    private boolean suppressTerrainPrefetchReschedule;
    /** 路网存在未提交编辑事务时为 true（例如统一 Y 拖动中）。 */
    private BooleanSupplier pendingNetworkEditCheck = () -> false;
    /** 发布地形任务结果时读取当前 live 路网（几何/投影必须重新校验）。 */
    private Supplier<RoadNetwork> liveNetworkLookup = () -> null;
    /** 测试可覆盖世界键；生产默认识别当前客户端世界。 */
    private Supplier<String> worldKeyLookup;
    /** Phase 2.6.4.2B.3 (B3-08): 离线/无头测试注入的地形采集钩子（生产恒为 null）。 */
    private OfflinePreviewTerrainHooks offlinePreviewTerrainHooks;
    /** 纵断面「地形与预览」就地反馈（取消/失败等），不走顶栏。 */
    private String terrainUiMessage = "";
    private RoadStatus.Severity terrainUiSeverity = RoadStatus.Severity.INFO;

    public RoadPreviewManager(RoadProjectStatus status, PluginContext host) {
        this.status = status;
        this.host = Objects.requireNonNull(host, "host");
        this.worldKeyLookup = this::detectCurrentWorldKey;
    }

    public void setNetworkGenerator(RoadNetworkGenerator networkGenerator) {
        this.networkGenerator = networkGenerator;
    }

    /** IGA02/IGA03: 清空当前路网生成器的单边/路口增量复用缓存（切项目、插件卸载时调用）。 */
    public void clearIncrementalGenerationCache() {
        if (networkGenerator != null) {
            networkGenerator.clearIncrementalCache();
        }
    }

    public void setPendingNetworkEditCheck(BooleanSupplier pendingNetworkEditCheck) {
        this.pendingNetworkEditCheck =
            pendingNetworkEditCheck != null ? pendingNetworkEditCheck : () -> false;
    }

    public void setLiveNetworkLookup(Supplier<RoadNetwork> liveNetworkLookup) {
        this.liveNetworkLookup = liveNetworkLookup != null ? liveNetworkLookup : () -> null;
    }

    public void setWorldKeyLookup(Supplier<String> worldKeyLookup) {
        this.worldKeyLookup = worldKeyLookup != null
            ? worldKeyLookup
            : this::detectCurrentWorldKey;
    }

    /**
     * Phase 2.6.4.2B.3 (B3-08): 离线/无头测试专用地形采集注入钩子，
     * 允许测试在无 OpenGL 客户端世界下完整驱动真实生产 {@link RoadPreviewManager} + {@link RoadNetworkPreviewJob} 调度路径。
     */
    public record OfflinePreviewTerrainHooks(
            Supplier<RoadTerrainSnapshotReadiness.ProductionContext> productionContextSupplier,
            Supplier<com.plot.core.terrain.TerrainSampler> liveSamplerSupplier,
            Supplier<RoadTerrainSnapshotDiagnostics.VoxelFlagsReader> voxelReaderSupplier,
            String dimensionId) {
    }

    /** 测试专用：注入离线地形采集上下文；传 {@code null} 恢复真实客户端世界路径。 */
    public void setOfflinePreviewTerrainHooksForTest(OfflinePreviewTerrainHooks hooks) {
        this.offlinePreviewTerrainHooks = hooks;
    }

    OfflinePreviewTerrainHooks offlinePreviewTerrainHooks() {
        return offlinePreviewTerrainHooks;
    }

    /** 测试专用：访问当前在途预览任务以验收阶段、会话与零重复 Prepare 契约。 */
    public RoadNetworkPreviewJob activePreviewJobForTest() {
        return previewJob;
    }

    RoadTerrainSnapshotReadiness.ProductionContext currentTerrainProductionContext(World world) {
        if (offlinePreviewTerrainHooks != null && offlinePreviewTerrainHooks.productionContextSupplier() != null) {
            return offlinePreviewTerrainHooks.productionContextSupplier().get();
        }
        if (world == null || networkGenerator == null || networkGenerator.coordinateTransformer() == null) {
            return null;
        }
        String worldKey = currentWorldKey();
        String dimId = resolveCurrentWorldDimensionId(world);
        long epoch = RoadCorridorTerrainPrefetch.worldTerrainEpoch();
        String projFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(
            networkGenerator.coordinateTransformer());
        return new RoadTerrainSnapshotReadiness.ProductionContext(worldKey, dimId, epoch, projFp);
    }

    private void bumpOverviewChartCache() {
        overviewChartCache.clear();
    }

    private boolean hasPendingNetworkEdit() {
        return pendingNetworkEditCheck.getAsBoolean();
    }

    public Map<String, Integer> getLastNodeElevations() {
        return lastNodeElevations;
    }

    /** 地形/预览上下文变更计数，供 UI 缓存失效。 */
    public long getTerrainRevision() {
        return terrainRevision;
    }

    /** 是否曾有过预览且因路网/参数/世界地形变更而失效，供 UI 切换「重新计算」文案。 */
    public boolean needsPreviewRecalc() {
        return previewNeedsRecalc || (hasValidPreview() && !previewTerrainEpochMatchesCurrent());
    }

    /** 是否仍保留沿路径的地形纵断面采样（纵断面编辑会话用）。 */
    public boolean hasProfileSampling() {
        return !lastEdgeResults.isEmpty();
    }

    private void bumpTerrainRevision() {
        terrainRevision++;
        bumpOverviewChartCache();
    }

    /**
     * 分离道路几何变化与世界地表变化：
     * <ul>
     *   <li>仅移动节点 / 改折线 → 更新几何指纹；预取缓存键本就会变，不 bump 世界世代</li>
     *   <li>走廊中段地表 Y 变化 → {@link RoadCorridorTerrainPrefetch#notifyWorldTerrainChanged()}</li>
     * </ul>
     */
    /** TCB03: 预览重算前的地形缓存处置决策。 */
    public enum TerrainResampleDecision {
        /** 缓存有效且地表未变，直接复用。 */
        REUSE_CACHE,
        /** 已由确认的局部方块事件完成区块级驱逐，保留未受影响缓存列。 */
        PRESERVE_LOCAL_EVICTION,
        /** 仅道路几何变化，按新几何指纹重建而不冲刷世界地形世代。 */
        GEOMETRY_ONLY,
        /** 未知来源的地表变化或缓存不可用，保守全量重采样。 */
        FORCE_FULL_RESAMPLE
    }

    /**
     * TCB03/TCC04: 分离四类变化原因；当存在混合变更（已确认局部修改 + 未受影响区域仍有未知地表变化）时，
     * 通过 {@code unaffectedSurfaceChanged} 保守回退全量重采样，避免误保留陈旧缓存。
     */
    TerrainResampleDecision evaluateTerrainResampleDecision(
            long geometry,
            long surface,
            boolean cacheReady) {
        return evaluateTerrainResampleDecision(geometry, surface, cacheReady, false);
    }

    TerrainResampleDecision evaluateTerrainResampleDecision(
            long geometry,
            long surface,
            boolean cacheReady,
            boolean unaffectedSurfaceChanged) {
        long localCount = RoadCorridorTerrainPrefetch.localInvalidationCount();
        boolean confirmedLocalChange = localCount != lastSeenLocalInvalidationCount;
        boolean geometryChanged = lastRoadGeometryFingerprint != 0L
            && geometry != lastRoadGeometryFingerprint;
        boolean surfaceChanged = lastWorldTerrainSampleFingerprint != 0L
            && surface != lastWorldTerrainSampleFingerprint
            && surface != 0L;

        lastRoadGeometryFingerprint = geometry;
        if (surface != 0L) {
            lastWorldTerrainSampleFingerprint = surface;
        }
        lastSeenLocalInvalidationCount = localCount;

        if (geometryChanged) {
            // LRB01: 若非脏区块探针同时检测到地表变化，不得被 GEOMETRY_ONLY 吞掉，保守全量重采
            if (unaffectedSurfaceChanged) {
                return TerrainResampleDecision.FORCE_FULL_RESAMPLE;
            }
            return TerrainResampleDecision.GEOMETRY_ONLY;
        }
        if (confirmedLocalChange && cacheReady) {
            // TCC04: 若除局部失效区块之外的未受影响区域探针也发生变化，保守全量重采样
            if (unaffectedSurfaceChanged) {
                return TerrainResampleDecision.FORCE_FULL_RESAMPLE;
            }
            return TerrainResampleDecision.PRESERVE_LOCAL_EVICTION;
        }
        if (!cacheReady) {
            return TerrainResampleDecision.FORCE_FULL_RESAMPLE;
        }
        if (surface == 0L) {
            return TerrainResampleDecision.FORCE_FULL_RESAMPLE;
        }
        if (surfaceChanged) {
            return TerrainResampleDecision.FORCE_FULL_RESAMPLE;
        }
        return TerrainResampleDecision.REUSE_CACHE;
    }

    /** LRB01: 比较已确认脏区块之外的探针区块指纹，发现任一非脏区块变化即返回 true（保守全量重采）。 */
    static boolean hasUnaffectedChunkSurfaceChange(
            Map<Long, Long> previousByChunk,
            Map<Long, Long> currentByChunk,
            Set<Long> confirmedDirtyChunks) {
        if (previousByChunk == null || previousByChunk.isEmpty()) {
            return false;
        }
        if (currentByChunk == null || currentByChunk.isEmpty()) {
            return true;
        }
        Set<Long> dirty = confirmedDirtyChunks != null ? confirmedDirtyChunks : Set.of();
        for (Map.Entry<Long, Long> entry : previousByChunk.entrySet()) {
            long chunkKey = entry.getKey();
            if (dirty.contains(chunkKey)) {
                continue;
            }
            Long currentFp = currentByChunk.get(chunkKey);
            if (!Objects.equals(entry.getValue(), currentFp)) {
                return true;
            }
        }
        return false;
    }

    private void syncWorldTerrainPrefetchEpoch(RoadNetwork network) {
        if (network == null || networkGenerator == null) {
            return;
        }
        long geometry = RoadWorldTerrainProbe.geometryFingerprint(network);
        long surface = worldSurfaceFingerprint(network);
        Map<Long, Long> currentByChunk = worldSurfaceFingerprintsByChunk(network);
        boolean unaffectedChanged = hasUnaffectedChunkSurfaceChange(
            lastWorldTerrainSurfaceByChunk, currentByChunk, RoadCorridorTerrainPrefetch.dirtyChunkKeysSnapshot());
        World world = RoadNetworkGenerator.getClientWorld();
        boolean cacheReady = world != null && RoadCorridorTerrainPrefetch.isCacheReady(
            network, world, networkGenerator.getConfig(), networkGenerator.coordinateTransformer());
        TerrainResampleDecision decision = evaluateTerrainResampleDecision(
            geometry, surface, cacheReady, unaffectedChanged);
        if (!currentByChunk.isEmpty()) {
            lastWorldTerrainSurfaceByChunk = currentByChunk;
            RoadCorridorTerrainPrefetch.clearConfirmedDirtyChunksBaseline();
        }
        if (decision == TerrainResampleDecision.FORCE_FULL_RESAMPLE && surface != 0L && cacheReady) {
            RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
            // MCB05: 地形世代推进后及时释放旧世代增量缓存条目
            networkGenerator.incrementalCache().purgeStaleEntries(
                RoadCorridorTerrainPrefetch.currentWorldSessionKey(),
                RoadCorridorTerrainPrefetch.worldTerrainEpoch());
            LOGGER.debug("检测到未知来源或混合走廊地表变更，走廊预取缓存已全量失效");
        } else if (decision == TerrainResampleDecision.PRESERVE_LOCAL_EVICTION) {
            LOGGER.debug("检测到已确认局部区块失效（未受影响区块无变化），保留未受影响走廊预取缓存");
        } else if (decision == TerrainResampleDecision.GEOMETRY_ONLY) {
            LOGGER.debug("道路几何已变，预取将按新几何指纹重建（不冲刷世界地形世代）");
        }
    }

    /**
     * 用户主动重算纵断面 / 预览时强制丢弃预取缓存，兜底刷子中段改地却未被探针命中的情况。
     */
    public void forceWorldTerrainResample() {
        RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
        if (networkGenerator != null) {
            networkGenerator.incrementalCache().purgeStaleEntries(
                RoadCorridorTerrainPrefetch.currentWorldSessionKey(),
                RoadCorridorTerrainPrefetch.worldTerrainEpoch());
        }
        lastWorldTerrainSampleFingerprint = 0L;
        lastWorldTerrainSurfaceByChunk = Map.of();
        lastSeenLocalInvalidationCount = RoadCorridorTerrainPrefetch.localInvalidationCount();
        bumpTerrainRevision();
        LOGGER.debug("已强制失效走廊地形预取（用户重算）");
    }

    /**
     * TCB03/LRB01: 全量预览是否需要冲刷走廊预取：
     * 仅在缓存未就绪、未知来源地表变更或混合变更（未受影响区块探针变化）时全量重采；
     * 纯几何移动与仅限已确认脏区块的局部方块修改保留未受影响的预取列。
     */
    private boolean shouldForceTerrainResampleForPreview(RoadNetwork network, World world) {
        if (network == null || world == null || networkGenerator == null) {
            return true;
        }
        boolean cacheReady = RoadCorridorTerrainPrefetch.isCacheReady(
            network, world, networkGenerator.getConfig(), networkGenerator.coordinateTransformer());
        long geometry = RoadWorldTerrainProbe.geometryFingerprint(network);
        long surface = worldSurfaceFingerprint(network);
        Map<Long, Long> currentByChunk = worldSurfaceFingerprintsByChunk(network);
        boolean unaffectedChanged = hasUnaffectedChunkSurfaceChange(
            lastWorldTerrainSurfaceByChunk, currentByChunk, RoadCorridorTerrainPrefetch.dirtyChunkKeysSnapshot());
        TerrainResampleDecision decision = evaluateTerrainResampleDecision(
            geometry, surface, cacheReady, unaffectedChanged);
        if (!currentByChunk.isEmpty()) {
            lastWorldTerrainSurfaceByChunk = currentByChunk;
            RoadCorridorTerrainPrefetch.clearConfirmedDirtyChunksBaseline();
        }
        return decision == TerrainResampleDecision.FORCE_FULL_RESAMPLE;
    }

    private Map<Long, Long> worldSurfaceFingerprintsByChunk(RoadNetwork network) {
        if (network == null || networkGenerator == null) {
            return Map.of();
        }
        World world = RoadNetworkGenerator.getClientWorld();
        if (world == null) {
            return Map.of();
        }
        return RoadWorldTerrainProbe.surfaceFingerprintsByChunk(
            network,
            networkGenerator.createTerrainSampler(world),
            networkGenerator.getConfig(),
            networkGenerator.coordinateTransformer());
    }

    private void invalidateManualProfilesIfTerrainChanged(RoadNetwork network) {
        if (network == null || networkGenerator == null) {
            return;
        }
        syncWorldTerrainPrefetchEpoch(network);
        long fingerprint = combinedTerrainFingerprint(network);
        if (lastPreviewTerrainFingerprint != 0L && fingerprint != lastPreviewTerrainFingerprint) {
            LOGGER.debug("检测到地形/几何变更，预览将重新采样");
        }
    }

    private long combinedTerrainFingerprint(RoadNetwork network) {
        long geometry = RoadWorldTerrainProbe.geometryFingerprint(network);
        long surface = worldSurfaceFingerprint(network);
        return 31L * geometry + surface;
    }

    private long worldSurfaceFingerprint(RoadNetwork network) {
        if (network == null || networkGenerator == null) {
            return 0L;
        }
        World world = RoadNetworkGenerator.getClientWorld();
        if (world == null) {
            return 0L;
        }
        return RoadWorldTerrainProbe.surfaceFingerprint(
            network,
            networkGenerator.createTerrainSampler(world),
            networkGenerator.getConfig());
    }

    public RoadGenerationResult getLastGenerationResult() {
        return lastGenerationResult;
    }

    public Map<String, RoadGenerationResult> getLastEdgeResults() {
        return lastEdgeResults;
    }

    public RoadNetwork getLastProfileNetwork() {
        return lastProfileNetwork;
    }

    public RoadProfileChartData getRoadProfileChart(String roadId) {
        if (roadId == null || lastRoadProfiles.isEmpty()) {
            return null;
        }
        return lastRoadProfiles.get(roadId);
    }

    /**
     * 概览图表：
     * <ul>
     *   <li>Level-1 fresh → 当前地形（可叠加过期设计参考）</li>
     *   <li>完整图表与当前路网/世界一致且未标记过期 → 允许显示</li>
     *   <li>否则不回退过期 Level-1 或过期完整图</li>
     * </ul>
     * 合成结果按版本缓存，避免 ImGui 每帧重复 withTerrainGround。
     */
    public RoadProfileChartData getOverviewChart(RoadNetwork network, String roadId) {
        if (network == null || roadId == null || roadId.isBlank()) {
            return null;
        }
        Road road = network.getRoad(roadId);
        RoadTerrainProfileData terrain = getTerrainProfile(network, roadId);
        TerrainProfileKey liveKey = road != null ? currentTerrainKey(network, road) : null;
        boolean terrainFresh = liveKey != null
            && terrain != null
            && terrain.hasRenderableTerrain()
            && terrain.matches(liveKey);
        RoadProfileChartData full = getRoadProfileChart(roadId);
        boolean fullCurrent = isFullProfileChartCurrent(full);

        OverviewChartCacheEntry cached = overviewChartCache.get(roadId);
        long cacheToken = overviewCacheToken(liveKey, terrain, full, terrainFresh, fullCurrent);
        if (cached != null && cached.token() == cacheToken) {
            return cached.chart();
        }

        RoadProfileChartData chart = null;
        if (fullCurrent) {
            chart = full;
        } else if (terrainFresh) {
            if (full != null && full.hasProfileData()) {
                chart = full.withTerrainGround(terrain);
            } else {
                chart = RoadProfileChartData.fromTerrain(terrain);
            }
        }

        overviewChartCache.put(roadId, new OverviewChartCacheEntry(cacheToken, chart));
        return chart;
    }

    /**
     * 首次进入纵断面且当前道路无有效 Level-1 缓存时，自动排队一次轻量读取。
     * 同键只请求一次；路网拖动中不触发；失败不每帧重试。
     */
    public void maybeAutoRefreshTerrainProfile(RoadNetwork network, Road road) {
        if (network == null || road == null || hasPendingNetworkEdit()) {
            return;
        }
        if (isTerrainProfileJobRunning()) {
            return;
        }
        if (!RoadStationing.isStationable(network, road)) {
            return;
        }
        TerrainProfileKey key = currentTerrainKey(network, road);
        if (key == null || terrainProfileCache.isFresh(key)) {
            return;
        }
        String token = encodeTerrainKey(key);
        if (!autoTerrainRequestTokens.add(token)) {
            return;
        }
        refreshTerrainProfile(network, road.getId(), false);
    }

    private boolean isFullProfileChartCurrent(RoadProfileChartData full) {
        return full != null
            && full.canRenderChart()
            && !needsPreviewRecalc()
            && previewWorldMatchesCurrent()
            && previewTerrainEpochMatchesCurrent();
    }

    private static long overviewCacheToken(
            TerrainProfileKey liveKey,
            RoadTerrainProfileData terrain,
            RoadProfileChartData full,
            boolean terrainFresh,
            boolean fullCurrent) {
        long hash = 17L;
        hash = 31L * hash + (liveKey != null ? liveKey.hashCode() : 0);
        hash = 31L * hash + (terrain != null ? System.identityHashCode(terrain) : 0);
        hash = 31L * hash + (full != null ? System.identityHashCode(full) : 0);
        hash = 31L * hash + (terrainFresh ? 1 : 0);
        hash = 31L * hash + (fullCurrent ? 1 : 0);
        return hash;
    }

    private static String encodeTerrainKey(TerrainProfileKey key) {
        return key.worldId() + '|'
            + key.roadId() + '|'
            + key.geometryFingerprint() + '|'
            + key.transformFingerprint() + '|'
            + key.terrainEpoch() + '|'
            + Double.doubleToLongBits(key.sampleSpacing());
    }

    private record OverviewChartCacheEntry(long token, RoadProfileChartData chart) {
    }

    public RoadTerrainProfileData getTerrainProfile(RoadNetwork network, String roadId) {
        return terrainProfileCache.get(roadId);
    }

    public boolean isTerrainProfileFresh(RoadNetwork network, Road road) {
        TerrainProfileKey key = currentTerrainKey(network, road);
        return key != null && terrainProfileCache.isFresh(key);
    }

    public boolean isTerrainProfileStale(RoadNetwork network, Road road) {
        TerrainProfileKey key = currentTerrainKey(network, road);
        return key != null && terrainProfileCache.isStale(key);
    }

    public boolean isTerrainProfileJobRunning() {
        return terrainProfileJob != null && terrainProfileJob.isRunning();
    }

    public RoadTerrainProfileSamplingJob terrainProfileJob() {
        return terrainProfileJob;
    }

    public ICoordinateService hostCoordinates() {
        return host.coordinates();
    }

    public com.plot.core.terrain.TerrainSampler resolveTerrainSamplerForProfile(
            RoadNetwork network,
            World world) {
        if (world == null) {
            return null;
        }
        if (network != null && networkGenerator != null) {
            return networkGenerator.prepareTerrainForNetwork(network, world);
        }
        return com.plot.core.terrain.MinecraftTerrainSampler.of(world, host.coordinates());
    }

    public boolean refreshTerrainProfile(RoadNetwork network, String roadId, boolean force) {
        if (network == null || roadId == null || roadId.isBlank()) {
            return false;
        }
        return refreshTerrainProfiles(network, List.of(roadId), force);
    }

    /**
     * 一次性排队读取多条道路地形（概览「读取/更新地形」）。
     * 同帧只跑一条采样任务，完成后自动启动下一条。
     */
    public boolean refreshTerrainProfiles(
            RoadNetwork network, Collection<String> roadIds, boolean force) {
        if (network == null || roadIds == null || roadIds.isEmpty()) {
            return false;
        }
        World world = RoadNetworkGenerator.getClientWorld();
        if (world == null) {
            setTerrainUiFeedback(
                RoadStatus.Severity.ERROR,
                PlotI18n.tr("plugin.road.generate_world_unavailable"));
            clearToolbarIfPanelScoped();
            return false;
        }
        clearTerrainUiFeedback();
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        for (String roadId : roadIds) {
            if (roadId == null || roadId.isBlank()) {
                continue;
            }
            Road road = network.getRoad(roadId);
            if (road != null && RoadStationing.isStationable(network, road)) {
                ordered.add(roadId);
            }
        }
        if (ordered.isEmpty()) {
            setTerrainUiFeedback(
                RoadStatus.Severity.WARNING,
                PlotI18n.tr("plugin.road.terrain_profile.unavailable"));
            clearToolbarIfPanelScoped();
            return false;
        }

        cancelTerrainProfileJobSilently();
        clearTerrainRefreshQueue();
        pendingTerrainNetwork = network;
        pendingTerrainForce = force;
        pendingTerrainRoadIds.addAll(ordered);
        terrainBatchTotal = ordered.size();
        terrainBatchCompleted = 0;
        return startNextTerrainProfileJob();
    }

    public int terrainRefreshBatchTotal() {
        return terrainBatchTotal;
    }

    public int terrainRefreshBatchCompleted() {
        return terrainBatchCompleted;
    }

    private boolean startNextTerrainProfileJob() {
        while (!pendingTerrainRoadIds.isEmpty()) {
            String roadId = pendingTerrainRoadIds.pollFirst();
            if (beginTerrainProfileJob(pendingTerrainNetwork, roadId, pendingTerrainForce)) {
                publishTerrainSamplingStatus();
                return true;
            }
            terrainBatchCompleted++;
        }
        clearTerrainRefreshQueue();
        return false;
    }

    private boolean beginTerrainProfileJob(RoadNetwork network, String roadId, boolean force) {
        if (network == null || roadId == null || roadId.isBlank()) {
            return false;
        }
        Road road = network.getRoad(roadId);
        if (road == null || !RoadStationing.isStationable(network, road)) {
            return false;
        }
        World world = RoadNetworkGenerator.getClientWorld();
        if (world == null) {
            return false;
        }
        var config = networkGenerator != null ? networkGenerator.getConfig() : null;
        TerrainProfileKey key = RoadTerrainProfileSampler.buildKey(
            currentWorldKey(), network, road, host.coordinates(), config);
        if (!force && terrainProfileCache.isFresh(key)) {
            return false;
        }
        if (force) {
            terrainProfileCache.invalidate(roadId);
        }
        double spacing = RoadTerrainProfileSampler.resolveSpacing(config);
        var stations = RoadTerrainProfileSampler.buildStations(network, road, spacing);
        var points = RoadTerrainProfileSampler.resolvePoints(network, road, stations);
        var tangents = RoadTerrainProfileSampler.resolveTangents(points);
        double halfWidth = RoadTerrainProfileSampler.resolveRoadHalfWidth(network, road, config);
        double totalStation = RoadStationing.canonicalLength(network, road);
        terrainProfileJob = new RoadTerrainProfileSamplingJob(
            this, key, totalStation, stations, points, tangents, halfWidth, network, config);
        return true;
    }

    private void publishTerrainSamplingStatus() {
        // 采样进度由纵断面「地形与预览」行展示，不刷顶栏。
        clearToolbarIfPanelScoped();
    }

    private void clearTerrainRefreshQueue() {
        pendingTerrainRoadIds.clear();
        pendingTerrainNetwork = null;
        pendingTerrainForce = false;
        terrainBatchTotal = 0;
        terrainBatchCompleted = 0;
    }

    private void advanceTerrainRefreshQueueAfterJob() {
        terrainBatchCompleted++;
        if (pendingTerrainRoadIds.isEmpty()) {
            int total = terrainBatchTotal;
            clearTerrainRefreshQueue();
            if (total > 1) {
                status.clear();
            }
            return;
        }
        if (!startNextTerrainProfileJob() && terrainBatchTotal > 1) {
            status.clear();
        }
    }

    public void tickTerrainProfileJob() {
        if (terrainProfileJob != null && terrainProfileJob.isRunning()) {
            terrainProfileJob.tick();
        }
    }

    public void cancelTerrainProfileJob() {
        clearTerrainRefreshQueue();
        if (terrainProfileJob == null) {
            return;
        }
        terrainProfileJob.cancel();
        if (terrainProfileJob.isRunning()) {
            terrainProfileJob.tick();
        } else {
            terrainProfileJob = null;
        }
        setTerrainUiFeedback(
            RoadStatus.Severity.INFO,
            PlotI18n.tr("plugin.road.terrain_profile.cancelled"));
        clearToolbarIfPanelScoped();
    }

    public void cancelTerrainProfileJobSilently() {
        // 仅取消当前任务；批量 API 会在其后重建队列。勿在此 clearTerrainRefreshQueue。
        if (terrainProfileJob == null) {
            return;
        }
        terrainProfileJob.cancel();
        if (terrainProfileJob.isRunning()) {
            terrainProfileJob.tick();
        }
        terrainProfileJob = null;
    }

    public void updateTerrainProfileJobProgress(RoadTerrainProfileSamplingJob job) {
        if (job == null || terrainProfileJob != job) {
            return;
        }
        // 进度文案由纵断面面板 renderTerrainStatus 读取 job 计数，不刷顶栏。
        clearToolbarIfPanelScoped();
    }

    public void completeTerrainProfileJob(RoadTerrainProfileSamplingJob job, RoadTerrainProfileData data) {
        if (terrainProfileJob != job) {
            return;
        }
        terrainProfileJob = null;
        boolean multiBatch = terrainBatchTotal > 1;
        boolean moreQueued = !pendingTerrainRoadIds.isEmpty();
        if (data == null || !data.hasAnyValidSample()) {
            if (moreQueued || multiBatch) {
                advanceTerrainRefreshQueueAfterJob();
            } else {
                clearTerrainRefreshQueue();
                setTerrainUiFeedback(
                    RoadStatus.Severity.WARNING,
                    PlotI18n.tr("plugin.road.terrain_profile.read_failed"));
                clearToolbarIfPanelScoped();
            }
            return;
        }
        // 必须用当前 live 路网/投影/世界重建 key，禁止复制任务旧几何指纹。
        TerrainProfileKey expected = currentLiveTerrainKey(data.roadId());
        if (expected == null || !data.matches(expected)) {
            if (moreQueued || multiBatch) {
                advanceTerrainRefreshQueueAfterJob();
            } else {
                clearTerrainRefreshQueue();
                setTerrainUiFeedback(
                    RoadStatus.Severity.WARNING,
                    PlotI18n.tr("plugin.road.terrain_profile.rejected_stale"));
                clearToolbarIfPanelScoped();
            }
            return;
        }
        terrainProfileCache.put(data);
        bumpOverviewChartCache();
        if (moreQueued) {
            advanceTerrainRefreshQueueAfterJob();
            return;
        }
        // 单路或批量最后一条：收尾计数。地形质量提示改在纵断面「地形与预览」行展示，不刷顶部栏。
        clearTerrainRefreshQueue();
        clearTerrainUiFeedback();
        clearToolbarIfPanelScoped();
    }

    public void failTerrainProfileJob(RoadTerrainProfileSamplingJob job) {
        if (terrainProfileJob != job) {
            return;
        }
        terrainProfileJob = null;
        if (!pendingTerrainRoadIds.isEmpty() || terrainBatchTotal > 1) {
            advanceTerrainRefreshQueueAfterJob();
            return;
        }
        clearTerrainRefreshQueue();
        setTerrainUiFeedback(
            RoadStatus.Severity.ERROR,
            PlotI18n.tr("plugin.road.terrain_profile.read_failed"));
        clearToolbarIfPanelScoped();
    }

    public String terrainUiMessage() {
        return terrainUiMessage;
    }

    public RoadStatus.Severity terrainUiSeverity() {
        return terrainUiSeverity;
    }

    public boolean hasTerrainUiFeedback() {
        return terrainUiMessage != null && !terrainUiMessage.isBlank();
    }

    private void setTerrainUiFeedback(RoadStatus.Severity severity, String message) {
        terrainUiSeverity = severity != null ? severity : RoadStatus.Severity.INFO;
        terrainUiMessage = message != null ? message : "";
    }

    public void clearTerrainUiFeedback() {
        terrainUiMessage = "";
        terrainUiSeverity = RoadStatus.Severity.INFO;
    }

    private void clearToolbarIfPanelScoped() {
        com.plot.plugin.road.ui.RoadPanelScopedStatus.clearFromToolbarIfPresent(status);
    }

    public void finishCancelledTerrainProfileJob(RoadTerrainProfileSamplingJob job) {
        if (terrainProfileJob == job) {
            terrainProfileJob = null;
        }
    }

    private TerrainProfileKey currentTerrainKey(RoadNetwork network, Road road) {
        if (network == null || road == null) {
            return null;
        }
        var config = networkGenerator != null ? networkGenerator.getConfig() : null;
        return RoadTerrainProfileSampler.buildKey(
            currentWorldKey(), network, road, host.coordinates(), config);
    }

    /** 从 live 路网重新计算当前道路的 TerrainProfileKey（任务发布验收用）。 */
    private TerrainProfileKey currentLiveTerrainKey(String roadId) {
        if (roadId == null || roadId.isBlank()) {
            return null;
        }
        RoadNetwork network = liveNetworkLookup.get();
        if (network == null) {
            return null;
        }
        Road road = network.getRoad(roadId);
        if (road == null || !RoadStationing.isStationable(network, road)) {
            return null;
        }
        return currentTerrainKey(network, road);
    }

    public RoadNetworkGenerator.NetworkGenerationResult getLastNetworkGenerationResult() {
        return lastNetworkGenerationResult;
    }

    public RoadGenerationResult getLastEdgeResult(String edgeId) {
        if (edgeId == null || lastEdgeResults.isEmpty()) {
            return null;
        }
        return lastEdgeResults.get(edgeId);
    }

    public boolean isPreviewJobRunning() {
        return previewJob != null && previewJob.isRunning();
    }

    public RoadNetworkPreviewJob previewJob() {
        return previewJob;
    }

    /**
     * 启动分帧路网预览（UI 入口）。完成时可选自动投影虚影。
     *
     * @return 是否成功启动 job
     */
    public boolean startNetworkPreview(RoadNetwork network) {
        return startNetworkPreview(network, true);
    }

    /**
     * 轻量纵断面采样：仅更新 {@link #lastEdgeResults} 与节点标高，不生成建造预览或虚影。
     */
    public boolean calculateProfileSamplingOnly(RoadNetwork network) {
        if (network.getEdges().isEmpty()) {
            status.warning(PlotI18n.tr("plugin.road.no_edges"));
            return false;
        }
        if (hasPendingNetworkEdit()) {
            status.warning(PlotI18n.tr("plugin.road.preview_blocked_pending_edit"));
            return false;
        }

        World world = RoadNetworkGenerator.getClientWorld();
        if (world == null || networkGenerator == null) {
            LOGGER.warn("世界或生成器未就绪");
            status.error(PlotI18n.tr("plugin.road.generate_world_unavailable"));
            return false;
        }

        cancelPreviewJobSilently();
        // 用户主动采样：强制丢弃预取，兜底中段改地；预取完成回调路径不强制。
        if (!suppressTerrainPrefetchReschedule) {
            forceWorldTerrainResample();
        } else {
            syncWorldTerrainPrefetchEpoch(network);
        }
        try {
            RoadNetworkGenerator.ProfileSamplingResult sampling =
                networkGenerator.calculateProfileSampling(network, world);
            if (sampling.isEmpty()) {
                status.warning(PlotI18n.tr("plugin.road.profile_sampling_empty"));
                return false;
            }
            applyProfileSamplingResult(network, sampling);
            if (!suppressTerrainPrefetchReschedule) {
                var prefetchStatus = RoadCorridorTerrainPrefetch.cacheStatus(
                    network, world, networkGenerator.getConfig(), networkGenerator.coordinateTransformer());
                if (!prefetchStatus.isUsable()) {
                    pendingTerrainPrefetchRefresh = network;
                    if (RoadCorridorTerrainPrefetch.isPrefetchPending()) {
                        status.info(PlotI18n.tr("plugin.road.terrain_prefetch_pending"));
                    }
                } else if (prefetchStatus.coverage()
                        == RoadCorridorTerrainPrefetch.Coverage.PARTIAL) {
                    status.warning(partialPrefetchMessage(
                        "plugin.road.terrain_prefetch_partial", prefetchStatus));
                }
            }
            return true;
        } catch (RuntimeException e) {
            status.error(PlotI18n.tr("plugin.road.profile_sampling_failed"));
            LOGGER.error("纵断面采样失败: {}", e.getMessage(), e);
            return false;
        }
    }

    /**
     * 每帧轮询走廊地形预取。轻量纵断面与完整预览待刷新相互独立，不会互相清除。
     */
    public void tickTerrainPrefetch() {
        RoadCorridorTerrainPrefetch.pollCompleted(null);
        if (isPreviewJobRunning() || hasPendingNetworkEdit()) {
            return;
        }
        World world = RoadNetworkGenerator.getClientWorld();
        RoadNetwork profileNetwork = pendingTerrainPrefetchRefresh;
        if (profileNetwork != null
                && world != null
                && RoadCorridorTerrainPrefetch.isCacheReady(
                    profileNetwork,
                    world,
                    networkGenerator != null ? networkGenerator.getConfig() : null,
                    networkGenerator != null ? networkGenerator.coordinateTransformer() : null)) {
            pendingTerrainPrefetchRefresh = null;
            suppressTerrainPrefetchReschedule = true;
            try {
                if (calculateProfileSamplingOnly(profileNetwork)) {
                    var coverage = RoadCorridorTerrainPrefetch.cacheStatus(
                        profileNetwork,
                        world,
                        networkGenerator.getConfig(),
                        networkGenerator.coordinateTransformer());
                    if (coverage.coverage() == RoadCorridorTerrainPrefetch.Coverage.PARTIAL) {
                        status.warning(partialPrefetchMessage(
                            "plugin.road.terrain_prefetch_partial_applied", coverage));
                    } else {
                        status.info(PlotI18n.tr("plugin.road.terrain_prefetch_applied"));
                    }
                }
            } finally {
                suppressTerrainPrefetchReschedule = false;
            }
            // 不清除 pendingFullPreviewTerrainRefresh：两种刷新状态独立
        }
        if (pendingFullPreviewTerrainRefresh
                && world != null
                && previewNetwork != null
                && RoadCorridorTerrainPrefetch.isCacheReady(
                    previewNetwork,
                    world,
                    networkGenerator != null ? networkGenerator.getConfig() : null,
                    networkGenerator != null ? networkGenerator.coordinateTransformer() : null)) {
            pendingFullPreviewTerrainRefresh = false;
            previewNeedsRecalc = true;
            bumpTerrainRevision();
            var coverage = RoadCorridorTerrainPrefetch.cacheStatus(
                previewNetwork,
                world,
                networkGenerator != null ? networkGenerator.getConfig() : null,
                networkGenerator != null ? networkGenerator.coordinateTransformer() : null);
            if (coverage.coverage() == RoadCorridorTerrainPrefetch.Coverage.PARTIAL) {
                status.warning(partialPrefetchMessage(
                    "plugin.road.terrain_prefetch_partial_preview_stale", coverage));
            } else {
                status.info(PlotI18n.tr("plugin.road.terrain_prefetch_preview_stale"));
            }
        }
    }

    private static String partialPrefetchMessage(
            String key,
            RoadCorridorTerrainPrefetch.PrefetchStatus status) {
        return PlotI18n.tr(
            key,
            status.columnCount(),
            status.targetColumnCount(),
            status.uncoveredColumnCount());
    }

    public boolean startNetworkPreview(RoadNetwork network, boolean autoProjectGhosts) {
        if (network.getEdges().isEmpty()) {
            status.warning(PlotI18n.tr("plugin.road.no_edges"));
            return false;
        }
        if (hasPendingNetworkEdit()) {
            status.warning(PlotI18n.tr("plugin.road.preview_blocked_pending_edit"));
            return false;
        }

        World world = RoadNetworkGenerator.getClientWorld();
        boolean hasOfflineHooks = offlinePreviewTerrainHooks != null;
        if ((world == null && !hasOfflineHooks) || networkGenerator == null) {
            LOGGER.warn("世界或生成器未就绪");
            status.error(PlotI18n.tr("plugin.road.generate_world_unavailable"));
            return false;
        }

        long startupT0 = System.nanoTime();
        // 预取已就绪且走廊地表指纹未变时复用缓存，避免「预取刚完成又被强制冲刷」导致边生成冷采样卡顿。
        // 中段改地仍依赖 notifyWorldTerrainChanged / 地表探针；无法确认时继续强制重采样。
        long fpT0 = System.nanoTime();
        if (world != null) {
            if (shouldForceTerrainResampleForPreview(network, world)) {
                forceWorldTerrainResample();
            } else {
                syncWorldTerrainPrefetchEpoch(network);
                LOGGER.debug("走廊地形预取仍有效，跳过强制重采样");
            }
            invalidateManualProfilesIfTerrainChanged(network);
        }
        long fpElapsed = System.nanoTime() - fpT0;

        long preflightT0 = System.nanoTime();
        RoadElevationBounds elevationBounds = validationElevationBounds();
        RoadNetworkValidationReport preflight =
            RoadNetworkEngineeringValidator.analyzePreGeneration(network, elevationBounds);
        long preflightElapsed = System.nanoTime() - preflightT0;
        if (preflight.blocksBuild()) {
            invalidatePreview();
            status.error(PlotI18n.tr("plugin.road.preview_blocked_validation"));
            return false;
        }

        cancelPreviewJobSilently();
        long reqSeq = previewAsyncExecutor.nextRequestSeq();
        long reqCapT0 = System.nanoTime();
        RoadPreviewRequest request = RoadPreviewRequest.capture(
            reqSeq,
            network,
            networkGenerator.getConfig(),
            networkGenerator.coordinateTransformer(),
            activeProjectId,
            networkEditVersion,
            currentWorldKey(),
            RoadCorridorTerrainPrefetch.worldTerrainEpoch(),
            networkGenerator.incrementalCache().clearEpoch(),
            autoProjectGhosts);
        long reqCapElapsed = System.nanoTime() - reqCapT0;
        activePreviewRequest = request;
        // APB05: 详细施工区块足迹迁入后台前先开启保守保护标志，消除足迹注册完成前的检测空窗
        String dimId = world != null
            ? resolveCurrentWorldDimensionId(world)
            : (offlinePreviewTerrainHooks != null && offlinePreviewTerrainHooks.dimensionId() != null
                ? offlinePreviewTerrainHooks.dimensionId()
                : "");
        RoadCorridorTerrainPrefetch.markInflightPreviewDependencyPending(dimId);
        RoadPreviewFrameDiagnostics diagnostics = new RoadPreviewFrameDiagnostics(reqSeq);
        diagnostics.recordRequestCapture(reqCapElapsed);
        diagnostics.recordStartup(System.nanoTime() - startupT0, fpElapsed, preflightElapsed, 0L);
        activeGhostDiagnostics = diagnostics;
        previewJob = new RoadNetworkPreviewJob(
            network, request, diagnostics, autoProjectGhosts, networkGenerator, this);
        if (world != null && !RoadCorridorTerrainPrefetch.isCacheReady(
                network, world, networkGenerator.getConfig(), networkGenerator.coordinateTransformer())) {
            pendingFullPreviewTerrainRefresh = true;
        }
        updatePreviewJobProgress(previewJob);
        return true;
    }

    /** APB03: 设置当前活跃项目身份（切项目时递增版本并取消所有旧后台任务）。 */
    public void setActiveProjectId(String projectId) {
        String normalized = projectId != null ? projectId : "";
        if (!Objects.equals(this.activeProjectId, normalized)) {
            this.activeProjectId = normalized;
            this.networkEditVersion++;
            cancelPreviewJobSilently();
        }
    }

    /** APB03: 路网发生编辑时递增独立的编辑版本号（与 terrainRevision 解耦）。 */
    public void markNetworkEdited() {
        this.networkEditVersion++;
    }

    public long networkEditVersion() {
        return networkEditVersion;
    }

    /** APB03: 统一 8 维请求有效性门禁，供后台交付、主线程发布、Ghost 上传与建造前校验复用。 */
    public RoadPreviewRequestValidity.Result validatePreviewRequest(RoadPreviewRequest request) {
        long cfgFp = networkGenerator != null
            ? RoadPreviewRequest.computeConfigVersionFingerprint(networkGenerator.getConfig())
            : 0L;
        long projFp = networkGenerator != null && networkGenerator.coordinateTransformer() != null
            ? RoadPreviewRequest.computeProjectionVersionFingerprint(
                networkGenerator.coordinateTransformer().captureProjection(),
                networkGenerator.coordinateTransformer())
            : 0L;
        RoadPreviewRequestValidity.CurrentContext ctx = new RoadPreviewRequestValidity.CurrentContext(
            activePreviewRequest != null ? activePreviewRequest.requestId() : null,
            activePreviewRequest != null ? activePreviewRequest.requestSeq() : 0L,
            activeProjectId,
            networkEditVersion,
            cfgFp,
            projFp,
            currentWorldKey(),
            RoadCorridorTerrainPrefetch.worldTerrainEpoch());
        return RoadPreviewRequestValidity.validate(request, ctx);
    }

    boolean isPreviewRequestStillValid(RoadPreviewRequest request) {
        return validatePreviewRequest(request).valid();
    }

    void recordFinalPreviewDiagnostics(RoadNetworkPreviewJob job) {
        if (job != null && job.diagnostics() != null) {
            lastPreviewDiagnostics = job.diagnostics().snapshot();
        }
    }

    /** APB04: 插件关闭或销毁时优雅停止后台单工作线程。 */
    public void shutdownAsyncExecutor() {
        cancelPreviewJobSilently();
        previewAsyncExecutor.shutdown();
    }

    String resolveDimensionIdForJob(World world) {
        return resolveCurrentWorldDimensionId(world);
    }

    /** APA04/APA05: 返回最近一次预览的帧耗时与 Ghost 阶段诊断快照。 */
    public RoadPreviewFrameDiagnostics.Snapshot lastPreviewDiagnostics() {
        return lastPreviewDiagnostics;
    }

    /** APA06: 访问单后台有界工作线程执行器（供生命周期清理或专项测试使用）。 */
    public RoadPreviewAsyncExecutor previewAsyncExecutor() {
        return previewAsyncExecutor;
    }

    /** BGE01: 跨请求地形快照内存重叠追踪器。 */
    public com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator.CrossRequestBudgetTracker terrainBudgetTracker() {
        return terrainBudgetTracker;
    }

    public long currentCrossRequestTerrainMemoryBytes() {
        return terrainBudgetTracker.totalLiveBytes();
    }

    public long peakCrossRequestTerrainMemoryBytes() {
        return terrainBudgetTracker.peakOverlapBytes();
    }

    public void tickPreviewJob() {
        previewAsyncExecutor.drainMainThreadDeliveries();
        if (previewJob != null && previewJob.isRunning()) {
            previewJob.tick();
        }
    }

    /** APB04 / APB05: 无论 job.isRunning() 状态如何，取消路径必须完整清理执行器、在途施工依赖与 Ghost 队列。 */
    public void cancelPreviewJob() {
        previewAsyncExecutor.cancelAll("user-cancelled");
        if (previewJob == null) {
            cancelPendingGhostProjection();
            RoadCorridorTerrainPrefetch.clearInflightPreviewConstructionChunks();
            return;
        }
        RoadNetworkPreviewJob cancelledJob = previewJob;
        cancelledJob.cancelAndReleaseOnMainThread("user-cancelled");
        finishCancelledPreviewJob(cancelledJob);
        status.info(PlotI18n.tr("plugin.road.preview_cancelled"));
    }

    void updatePreviewJobProgress(RoadNetworkPreviewJob job) {
        // 预览进度由建造 Tab「预览：计算中…」展示，不再刷顶部状态栏以免重复。
    }

    /** Phase 2.6.4.2A (A): 发布预览结果但将 Ghost 批次准备交由后台纯线程安全转换，避免主线程一次性构造大列表。 */
    boolean completePreviewJobDeferringGhostPrep(
            RoadNetworkPreviewJob job,
            RoadNetworkGenerator.PreviewResult previewResult) {
        if (previewJob != job) {
            return false;
        }
        if (hasPendingNetworkEdit()) {
            previewJob = null;
            cancelPendingGhostProjection();
            lastGenerationResult = null;
            previewNetwork = null;
            lastNetworkGenerationResult = null;
            previewWorldTerrainEpoch = 0L;
            previewNeedsRecalc = true;
            clearGhostBlocksSafely();
            job.markFailed();
            status.warning(PlotI18n.tr("plugin.road.preview_blocked_pending_edit"));
            return false;
        }
        if (job.request() != null && !isPreviewRequestStillValid(job.request())) {
            invalidateStaleInflightPreviewJob(job);
            job.markCancelled();
            return false;
        }
        if (job.startWorldTerrainEpoch() != RoadCorridorTerrainPrefetch.worldTerrainEpoch()
                || (!job.startWorldKey().isEmpty() && !job.startWorldKey().equals(currentWorldKey()))) {
            invalidateStaleInflightPreviewJob(job);
            job.markFailed();
            return false;
        }
        RoadNetwork boundNet = job.request() != null ? job.request().networkSnapshotCopy() : job.sourceNetwork();
        lastPublishedPreviewRequest = job.request();
        applyPreviewResult(boundNet, previewResult, false, true, job.startWorldTerrainEpoch());
        return true;
    }

    void completePreviewJob(
            RoadNetworkPreviewJob job,
            RoadNetworkGenerator.PreviewResult previewResult,
            boolean autoProjectGhosts) {
        if (previewJob != job) {
            return;
        }
        if (hasPendingNetworkEdit()) {
            // 拖动等未提交编辑期间完成的旧作业不得标为当前可建造预览。
            previewJob = null;
            cancelPendingGhostProjection();
            lastGenerationResult = null;
            previewNetwork = null;
            lastNetworkGenerationResult = null;
            previewWorldTerrainEpoch = 0L;
            previewNeedsRecalc = true;
            clearGhostBlocksSafely();
            job.markFailed();
            status.warning(PlotI18n.tr("plugin.road.preview_blocked_pending_edit"));
            return;
        }
        // APB03: 统一 8 维请求有效性门禁校验
        if (job.request() != null && !isPreviewRequestStillValid(job.request())) {
            invalidateStaleInflightPreviewJob(job);
            job.markCancelled();
            return;
        }
        // TCA01/TCA03: 作业期间地形世代或世界会话已变更，禁止发布陈旧预览
        if (job.startWorldTerrainEpoch() != RoadCorridorTerrainPrefetch.worldTerrainEpoch()
                || (!job.startWorldKey().isEmpty() && !job.startWorldKey().equals(currentWorldKey()))) {
            invalidateStaleInflightPreviewJob(job);
            job.markFailed();
            return;
        }
        // APB03: 绑定请求冻结的路网快照而非可能已被修改的实时路网引用
        RoadNetwork boundNet = job.request() != null ? job.request().networkSnapshotCopy() : job.sourceNetwork();
        lastPublishedPreviewRequest = job.request();
        applyPreviewResult(
            boundNet, previewResult, autoProjectGhosts, true, job.startWorldTerrainEpoch());
        if (!autoProjectGhosts || !hasPendingGhostProjection()) {
            previewJob = null;
        }
    }

    /** TCA01/TCA03/TCB04: 在途预览因世界地形变更或世界切换失效时丢弃旧作业并标记重算（仅作用于当前活跃 job）。 */
    void invalidateStaleInflightPreviewJob(RoadNetworkPreviewJob job) {
        if (previewJob != job) {
            return;
        }
        cancelPendingGhostProjection();
        previewJob = null;
        lastGenerationResult = null;
        previewNetwork = null;
        lastNetworkGenerationResult = null;
        previewWorldTerrainEpoch = 0L;
        previewNeedsRecalc = true;
        RoadCorridorTerrainPrefetch.clearInflightPreviewConstructionChunks();
        RoadCorridorTerrainPrefetch.clearPreviewConstructionChunks();
        clearGhostBlocksSafely();
        bumpTerrainRevision();
        LOGGER.debug("在途预览因世界地形或会话变更而失效");
    }

    void finishPreviewJobProjection(RoadNetworkPreviewJob job) {
        if (previewJob != job) {
            return;
        }
        long uiT0 = System.nanoTime();
        previewJob = null;
        applyPreviewReadyStatus();
        job.diagnostics().recordGhostFinalUiUpdate(System.nanoTime() - uiT0);
        lastPreviewDiagnostics = job.diagnostics().snapshot();
    }

    void failPreviewJob(RoadNetworkPreviewJob job) {
        failPreviewJob(job, null);
    }

    void failPreviewJob(RoadNetworkPreviewJob job, Throwable error) {
        if (previewJob != job) {
            return;
        }
        cancelPendingGhostProjection();
        previewJob = null;
        lastGenerationResult = null;
        previewNetwork = null;
        previewWorldTerrainEpoch = 0L;
        RoadCorridorTerrainPrefetch.clearInflightPreviewConstructionChunks();
        RoadCorridorTerrainPrefetch.clearPreviewConstructionChunks();
        clearProfileSamplingState();
        lastNetworkGenerationResult = null;
        status.error(PlotI18n.tr("plugin.road.generate_preview_failed"));
        if (error != null) {
            LOGGER.error("计算路网预览失败: {}", error.getMessage(), error);
        }
    }

    void finishCancelledPreviewJob(RoadNetworkPreviewJob job) {
        if (previewJob != job) {
            return;
        }
        cancelPendingGhostProjection();
        RoadCorridorTerrainPrefetch.clearInflightPreviewConstructionChunks();
        if (job != null && job.diagnostics() != null) {
            lastPreviewDiagnostics = job.diagnostics().snapshot();
        }
        previewJob = null;
    }

    /** APB04 / APB05: 静默取消预览 job（切 Tab / 切项目 / 失效预览时统一取消后台执行器并清理在途依赖）。 */
    public void cancelPreviewJobSilently() {
        previewAsyncExecutor.cancelAll("silent-cancel");
        if (previewJob != null) {
            RoadNetworkPreviewJob cancelledJob = previewJob;
            cancelledJob.cancelAndReleaseOnMainThread("silent-cancel");
            finishCancelledPreviewJob(cancelledJob);
        } else {
            cancelPendingGhostProjection();
            RoadCorridorTerrainPrefetch.clearInflightPreviewConstructionChunks();
        }
    }

    /**
     * 同步计算路网预览（基准 / 测试 / 无 tick 循环时使用）。
     */
    public boolean calculateNetworkPreview(RoadNetwork network) {
        return calculateNetworkPreview(network, true);
    }

    public boolean calculateNetworkPreview(RoadNetwork network, boolean autoProjectGhosts) {
        if (network.getEdges().isEmpty()) {
            status.warning(PlotI18n.tr("plugin.road.no_edges"));
            return false;
        }
        if (hasPendingNetworkEdit()) {
            status.warning(PlotI18n.tr("plugin.road.preview_blocked_pending_edit"));
            return false;
        }

        invalidateManualProfilesIfTerrainChanged(network);

        RoadElevationBounds elevationBounds = validationElevationBounds();
        RoadNetworkValidationReport preflight =
            RoadNetworkEngineeringValidator.analyzePreGeneration(network, elevationBounds);
        if (preflight.blocksBuild()) {
            invalidatePreview();
            status.error(PlotI18n.tr("plugin.road.preview_blocked_validation"));
            return false;
        }

        World world = RoadNetworkGenerator.getClientWorld();
        if (world == null || networkGenerator == null) {
            LOGGER.warn("世界或生成器未就绪");
            status.error(PlotI18n.tr("plugin.road.generate_world_unavailable"));
            return false;
        }

        // TCC02: 同步预览在生成开始时捕获世界身份与地形世代并注册在途施工依赖，结果发布前再次核验
        long startEpoch = RoadCorridorTerrainPrefetch.worldTerrainEpoch();
        String startWorldKey = currentWorldKey();
        RoadCorridorTerrainPrefetch.registerInflightPreviewConstructionChunks(
            resolveCurrentWorldDimensionId(world),
            RoadCorridorTerrainPrefetch.computeConservativeNetworkChunkFootprint(
                network, networkGenerator.coordinateTransformer(), 1));
        try {
            RoadNetworkGenerator.PreviewResult previewResult = networkGenerator.generatePreview(network, world);
            if (RoadCorridorTerrainPrefetch.worldTerrainEpoch() != startEpoch
                    || (!startWorldKey.isEmpty() && !startWorldKey.equals(currentWorldKey()))) {
                invalidatePreview();
                return false;
            }
            applyPreviewResult(network, previewResult, autoProjectGhosts, false, startEpoch);
            return lastGenerationResult != null && !lastGenerationResult.placementRecords.isEmpty();
        } catch (RuntimeException e) {
            lastGenerationResult = null;
            previewNetwork = null;
            clearProfileSamplingState();
            lastNetworkGenerationResult = null;
            status.error(PlotI18n.tr("plugin.road.generate_preview_failed"));
            LOGGER.error("计算路网预览失败: {}", e.getMessage(), e);
            return false;
        } finally {
            RoadCorridorTerrainPrefetch.clearInflightPreviewConstructionChunks();
        }
    }

    private void applyProfileSamplingResult(
            RoadNetwork network,
            RoadNetworkGenerator.ProfileSamplingResult sampling) {
        previewNetwork = network;
        applyProfileSamplingState(sampling);
        bumpTerrainRevision();
        status.success(PlotI18n.tr(
            "plugin.road.profile_sampling_ready",
            sampling.edgeResults().size()));
    }

    private void applyPreviewResult(
            RoadNetwork network,
            RoadNetworkGenerator.PreviewResult previewResult,
            boolean autoProjectGhosts,
            boolean incrementalGhosts,
            long terrainEpoch) {
        lastGenerationResult = previewResult.aggregate();
        previewNetwork = network;
        applyProfileSamplingState(previewResult);
        lastNetworkGenerationResult = previewResult.networkResult();
        lastPreviewTerrainFingerprint = combinedTerrainFingerprint(network);
        previewWorldKey = currentWorldKey();
        previewWorldTerrainEpoch = terrainEpoch;
        // TCB01/TCC01/LRB03: 同一把锁内原子交接在途施工依赖 → 已完成预览施工依赖（含全网走廊 + 放置记录 ±1 区块）
        if (lastGenerationResult != null && !lastGenerationResult.placementRecords.isEmpty()) {
            Set<Long> completedChunks = new LinkedHashSet<>(
                RoadCorridorTerrainPrefetch.computeConservativeChunkFootprint(
                    lastGenerationResult.placementRecords.keySet(), 1));
            if (network != null && networkGenerator != null) {
                completedChunks.addAll(RoadCorridorTerrainPrefetch.computeConservativeNetworkChunkFootprint(
                    network, networkGenerator.coordinateTransformer(), networkGenerator.getConfig(), 1));
            }
            RoadCorridorTerrainPrefetch.promoteInflightToCompletedPreviewConstructionChunks(
                resolveCurrentWorldDimensionId(RoadNetworkGenerator.getClientWorld()),
                completedChunks);
        } else {
            RoadCorridorTerrainPrefetch.promoteInflightToCompletedPreviewConstructionChunks(null, Set.of());
        }
        bumpTerrainRevision();

        if (lastGenerationResult == null || lastGenerationResult.placementRecords.isEmpty()) {
            status.warning(PlotI18n.tr("plugin.road.generate_empty_result"));
            LOGGER.warn("路网预览未产生可投影方块");
            return;
        }

        if (lastGenerationResult.droppedSolidCount > 0) {
            LOGGER.error(
                "路网预览不完整：因实体上限丢弃 {} 个图元",
                lastGenerationResult.droppedSolidCount);
        }

        LOGGER.info("路网预览: 挖{} 填{} 路灯{} 丢弃{}",
            lastGenerationResult.cutVolume, lastGenerationResult.fillVolume,
            lastGenerationResult.streetlightCount,
            lastGenerationResult.droppedSolidCount);
        // Explicit full preview is authoritative. startNetworkPreview force-resamples
        // terrain and may arm pendingFullPreviewTerrainRefresh; if prefetch finishes
        // afterwards, do not immediately flip this successful preview back to stale.
        previewNeedsRecalc = false;
        pendingFullPreviewTerrainRefresh = false;
        if (!autoProjectGhosts) {
            applyPreviewReadyStatus();
            return;
        }
        if (incrementalGhosts) {
            beginGhostProjection(lastGenerationResult);
            if (!hasPendingGhostProjection()) {
                applyPreviewReadyStatus();
            } else {
                status.progress(PlotI18n.tr(
                    "plugin.road.preview_ghost_uploading",
                    0,
                    pendingGhostUploadTotal));
            }
            return;
        }
        projectRoadPreview();
        applyPreviewReadyStatus();
    }

    boolean hasPendingGhostProjection() {
        return pendingGhostUpload != null || pendingPrebuiltGhostBatches != null;
    }

    int ghostProjectionProcessed() {
        return pendingGhostUploadIndex;
    }

    int ghostProjectionTotal() {
        return pendingGhostUploadTotal;
    }

    /** Phase 2.6.4.2A (A): 接收后台预构建的不可变 Ghost 批次列表，主线程无需再构造大列表与 LinkedHashMap。 */
    void beginPrebuiltGhostProjection(
            List<Map<net.minecraft.util.math.BlockPos, String>> batches,
            int totalBlocks) {
        cancelPendingGhostProjection();
        if (batches == null || batches.isEmpty() || totalBlocks <= 0) {
            clearGhostBlocksSafely();
            return;
        }
        pendingPrebuiltGhostBatches = batches;
        pendingPrebuiltGhostBatchIndex = 0;
        pendingGhostUploadIndex = 0;
        pendingGhostUploadTotal = totalBlocks;
        pendingGhostClear = true;
        pendingGhostRequestSeq = lastPublishedPreviewRequest != null
            ? lastPublishedPreviewRequest.requestSeq()
            : 0L;
    }

    /**
     * @return true if more ghost batches remain
     */
    boolean tickGhostProjection() {
        if (pendingGhostUpload == null && pendingPrebuiltGhostBatches == null) {
            return false;
        }
        // APB03 / TCB04 / G44-04: 若幽灵上传期间请求序号失配、取消、失效或世界地形世代变更，立即停止上传并清理旧幽灵
        if ((pendingGhostRequestSeq > 0L
                    && (lastPublishedPreviewRequest == null
                        || lastPublishedPreviewRequest.requestSeq() != pendingGhostRequestSeq
                        || lastPublishedPreviewRequest.isCancelled()))
                || (lastPublishedPreviewRequest != null && !isPreviewRequestStillValid(lastPublishedPreviewRequest))
                || (previewWorldTerrainEpoch > 0L && !previewTerrainEpochMatchesCurrent())) {
            cancelPendingGhostProjection();
            clearGhostBlocksSafely();
            previewNeedsRecalc = true;
            return false;
        }
        com.plot.api.world.IGhostBlockService ghostBlockManager = host.ghosts();
        if (ghostBlockManager == null) {
            cancelPendingGhostProjection();
            return false;
        }
        if (pendingGhostClear) {
            long clearT0 = System.nanoTime();
            ghostBlockManager.clearGhostBlocks(GhostBlockOwners.ROAD);
            if (activeGhostDiagnostics != null) {
                activeGhostDiagnostics.recordGhostClearOld(System.nanoTime() - clearT0);
                activeGhostDiagnostics.recordGhostTick(System.nanoTime() - clearT0);
            }
            pendingGhostClear = false;
            // 清完后本帧让出，避免与大批量上传叠在同一帧。
            return true;
        }
        long started = System.nanoTime();
        int uploaded = 0;
        if (pendingPrebuiltGhostBatches != null) {
            while (pendingPrebuiltGhostBatchIndex < pendingPrebuiltGhostBatches.size()
                    && uploaded < GHOST_BLOCKS_PER_TICK
                    && (uploaded == 0 || System.nanoTime() - started < GHOST_UPLOAD_BUDGET_NANOS)) {
                Map<net.minecraft.util.math.BlockPos, String> batch =
                    pendingPrebuiltGhostBatches.get(pendingPrebuiltGhostBatchIndex++);
                long addT0 = System.nanoTime();
                ghostBlockManager.addGhostBlocks(GhostBlockOwners.ROAD, batch);
                long addEnd = System.nanoTime();
                if (activeGhostDiagnostics != null) {
                    activeGhostDiagnostics.recordGhostBatch(0L, addEnd - addT0);
                }
                uploaded += batch.size();
                pendingGhostUploadIndex += batch.size();
            }
            if (activeGhostDiagnostics != null) {
                activeGhostDiagnostics.recordGhostTick(System.nanoTime() - started);
            }
            if (pendingPrebuiltGhostBatchIndex >= pendingPrebuiltGhostBatches.size()) {
                pendingPrebuiltGhostBatches = null;
                pendingPrebuiltGhostBatchIndex = 0;
                pendingGhostUploadIndex = 0;
                pendingGhostUploadTotal = 0;
                return false;
            }
            return true;
        }
        while (pendingGhostUploadIndex < pendingGhostUpload.size()
                && uploaded < GHOST_BLOCKS_PER_TICK
                && (uploaded == 0 || System.nanoTime() - started < GHOST_UPLOAD_BUDGET_NANOS)) {
            int end = Math.min(
                pendingGhostUploadIndex + Math.min(512, GHOST_BLOCKS_PER_TICK - uploaded),
                pendingGhostUpload.size());
            long mapT0 = System.nanoTime();
            Map<net.minecraft.util.math.BlockPos, String> batch =
                new LinkedHashMap<>(end - pendingGhostUploadIndex);
            for (int i = pendingGhostUploadIndex; i < end; i++) {
                Map.Entry<net.minecraft.util.math.BlockPos, String> entry = pendingGhostUpload.get(i);
                batch.put(entry.getKey(), entry.getValue());
            }
            long addT0 = System.nanoTime();
            ghostBlockManager.addGhostBlocks(GhostBlockOwners.ROAD, batch);
            long addEnd = System.nanoTime();
            if (activeGhostDiagnostics != null) {
                activeGhostDiagnostics.recordGhostBatch(addT0 - mapT0, addEnd - addT0);
            }
            uploaded += end - pendingGhostUploadIndex;
            pendingGhostUploadIndex = end;
        }
        if (activeGhostDiagnostics != null) {
            activeGhostDiagnostics.recordGhostTick(System.nanoTime() - started);
        }
        if (pendingGhostUploadIndex >= pendingGhostUpload.size()) {
            pendingGhostUpload = null;
            pendingGhostUploadIndex = 0;
            pendingGhostUploadTotal = 0;
            return false;
        }
        return true;
    }

    private void beginGhostProjection(RoadGenerationResult result) {
        cancelPendingGhostProjection();
        if (result == null || result.placementRecords.isEmpty()) {
            clearGhostBlocksSafely();
            return;
        }
        long convT0 = System.nanoTime();
        List<Map.Entry<net.minecraft.util.math.BlockPos, String>> entries =
            new ArrayList<>(result.placementRecords.size());
        for (BlockRecord record : result.placementRecords.values()) {
            if (record != null && record.pos != null && record.newBlockId != null) {
                entries.add(Map.entry(record.pos, record.newBlockId));
            }
        }
        long convElapsed = System.nanoTime() - convT0;
        if (activeGhostDiagnostics != null) {
            activeGhostDiagnostics.recordGhostBeginConvert(convElapsed, entries.size());
        }
        if (entries.isEmpty()) {
            clearGhostBlocksSafely();
            return;
        }
        pendingGhostUpload = entries;
        pendingGhostUploadIndex = 0;
        pendingGhostUploadTotal = entries.size();
        pendingGhostClear = true;
        pendingGhostRequestSeq = lastPublishedPreviewRequest != null
            ? lastPublishedPreviewRequest.requestSeq()
            : 0L;
    }

    private void cancelPendingGhostProjection() {
        pendingGhostUpload = null;
        pendingPrebuiltGhostBatches = null;
        pendingPrebuiltGhostBatchIndex = 0;
        pendingGhostUploadIndex = 0;
        pendingGhostUploadTotal = 0;
        pendingGhostClear = false;
        pendingGhostRequestSeq = 0L;
    }

    private void applyPreviewReadyStatus() {
        boolean partialFailure = lastNetworkGenerationResult != null
            && lastNetworkGenerationResult.hasPartialFailure();
        // 口径与建造面板一致：有校验阻断时不得写「可以落地建造」。
        StringBuilder message = new StringBuilder(partialFailure
            ? PlotI18n.tr("plugin.road.generate_preview_blocked")
            : PlotI18n.tr("plugin.road.generate_preview_ready"));
        RoadStatus.Severity severity = partialFailure
            ? RoadStatus.Severity.WARNING
            : RoadStatus.Severity.SUCCESS;
        if (partialFailure && lastNetworkGenerationResult != null) {
            message.append(" — ").append(PlotI18n.tr(
                "plugin.road.generate_partial_failure",
                lastNetworkGenerationResult.successEdgeCount(),
                lastNetworkGenerationResult.totalEdgeCount(),
                lastNetworkGenerationResult.getFailedEdgeIds().size(),
                lastNetworkGenerationResult.getSkippedJunctionIds().size()));
            List<String> details = lastNetworkGenerationResult.partialFailureDetails();
            if (!details.isEmpty()) {
                LOGGER.warn("路网预览部分失败明细: {}", String.join(" | ", details));
                String first = details.getFirst();
                if (first.length() > 160) {
                    first = first.substring(0, 157) + "...";
                }
                message.append(" — ").append(first);
            }
        }
        if (lastGenerationResult != null && lastGenerationResult.droppedSolidCount > 0) {
            message.append(" — ").append(PlotI18n.tr(
                "plugin.road.generate_dropped_solids",
                lastGenerationResult.droppedSolidCount));
            severity = RoadStatus.Severity.WARNING;
        }
        RoadPlacementVisibility.Analysis visibility = analyzeRoadVisibility();
        if (visibility != null && visibility.requiresWarning()) {
            message.append(" — ").append(RoadPlacementVisibility.formatWarningMessage(visibility));
            severity = RoadStatus.Severity.WARNING;
        }
        status.set(severity, message.toString());
    }

    public RoadPlacementVisibility.Analysis analyzeRoadVisibility() {
        if (lastGenerationResult == null) {
            return null;
        }
        ICoordinateService coords = (offlinePreviewTerrainHooks != null && networkGenerator != null)
            ? networkGenerator.coordinateTransformer()
            : host.coordinates();
        return RoadPlacementVisibility.analyze(lastGenerationResult, coords);
    }

    public String formatVisibilityWarning() {
        return RoadPlacementVisibility.formatWarningMessage(analyzeRoadVisibility());
    }

    public void projectRoadPreview() {
        if (lastGenerationResult == null) {
            return;
        }
        // Manual/sync projection replaces immediately; incremental job uses beginGhostProjection.
        cancelPendingGhostProjection();
        com.plot.api.world.IGhostBlockService ghostBlockManager = host.ghosts();
        if (ghostBlockManager == null) {
            return;
        }

        java.util.LinkedHashMap<net.minecraft.util.math.BlockPos, String> ghosts =
            new java.util.LinkedHashMap<>(lastGenerationResult.placementRecords.size());
        for (BlockRecord record : lastGenerationResult.placementRecords.values()) {
            ghosts.put(record.pos, record.newBlockId);
        }
        ghostBlockManager.replaceGhostBlocks(GhostBlockOwners.ROAD, ghosts);
    }

    public void clearPreview() {
        cancelPreviewJobSilently();
        cancelPendingGhostProjection();
        com.plot.api.world.IGhostBlockService ghostBlockManager = host.ghosts();
        if (ghostBlockManager != null) {
            ghostBlockManager.clearGhostBlocks(GhostBlockOwners.ROAD);
        }
        clearProfileSamplingState();
        lastNetworkGenerationResult = null;
        lastGenerationResult = null;
        previewNetwork = null;
        previewWorldTerrainEpoch = 0L;
        previewNeedsRecalc = false;
        RoadCorridorTerrainPrefetch.clearPreviewConstructionChunks();
        // 正式建造预览清除后仍可保留有效 Level-1 地形缓存。
    }

    /** 世界切换、插件卸载或路网重载时失效 Level-1 地形缓存。 */
    public void clearTerrainProfileCache() {
        clearTerrainRefreshQueue();
        cancelTerrainProfileJobSilently();
        terrainProfileCache.clear();
        autoTerrainRequestTokens.clear();
        bumpOverviewChartCache();
    }

    /**
     * 检查建造预览是否有效（含可投影方块）。
     */
    public boolean hasValidPreview() {
        return lastGenerationResult != null && !lastGenerationResult.placementRecords.isEmpty();
    }

    /** 当前预览可用于投影/建造：有效、未过期、世界与地形世代一致、不在计算中、无未提交路网编辑。 */
    public boolean isBuildPreviewCurrent() {
        return hasValidPreview()
            && !previewNeedsRecalc
            && !isPreviewJobRunning()
            && previewWorldMatchesCurrent()
            && previewTerrainEpochMatchesCurrent()
            && !hasPendingNetworkEdit();
    }

    /** TCA01: 检查已完成预览所基于的地形世代是否仍与当前世界地形世代一致。 */
    boolean previewTerrainEpochMatchesCurrent() {
        return previewWorldTerrainEpoch > 0L
            && previewWorldTerrainEpoch == RoadCorridorTerrainPrefetch.worldTerrainEpoch();
    }

    /** 测试/诊断：当前已完成预览绑定的世界地形世代。 */
    public long previewWorldTerrainEpoch() {
        return previewWorldTerrainEpoch;
    }

    /**
     * TCC01: 优先直接读取 {@link World#getRegistryKey()}，仅无 World 的离线单测回退解析真实生产格式
     * {@code minecraft:overworld|save:WorldName} / {@code minecraft:overworld|remote:host}（取首个 {@code |} 之前）。
     */
    String resolveCurrentWorldDimensionId(World world) {
        if (world != null && world.getRegistryKey() != null && world.getRegistryKey().getValue() != null) {
            return world.getRegistryKey().getValue().toString();
        }
        return extractWorldDimensionKey(previewWorldKey.isEmpty() ? currentWorldKey() : previewWorldKey);
    }

    static String extractWorldDimensionKey(String worldSessionKey) {
        if (worldSessionKey == null || worldSessionKey.isBlank()) {
            return null;
        }
        int sep = worldSessionKey.indexOf('|');
        String head = sep >= 0 ? worldSessionKey.substring(0, sep) : worldSessionKey;
        int nonceIdx = head.indexOf('#');
        String dim = nonceIdx >= 0 ? head.substring(0, nonceIdx) : head;
        return dim.contains(":") ? dim : null;
    }

    private boolean previewWorldMatchesCurrent() {
        // 失败关闭：任一侧空键视为不一致，避免无世界/切换存档时误放建造。
        String current = currentWorldKey();
        if (previewWorldKey.isEmpty() || current.isEmpty()) {
            return false;
        }
        return previewWorldKey.equals(current);
    }

    String currentWorldKey() {
        String key = worldKeyLookup.get();
        return key != null ? key : "";
    }

    /**
     * 世界会话身份：维度 + 存档名（单机）或远端地址，避免两个存档同维度主世界键碰撞。
     * 经 {@link com.plot.api.world.IClientWorldAccess}，不直接触碰 MinecraftClient。
     */
    private String detectCurrentWorldKey() {
        return RoadCorridorTerrainPrefetch.unifiedWorldSessionKey(host.clientWorld().worldSessionKey());
    }

    /**
     * 按路网变更类型失效预览：纵断面编辑仅标记建造预览过期，保留地形采样。
     */
    public void handleNetworkChanged(RoadChangeKind kind) {
        if (kind != null && kind.preservesProfileSampling()) {
            markBuildPreviewStalePreservingProfile();
            return;
        }
        invalidatePreview();
    }

    /** APB12: 统一推进路网编辑版本并使异步预览请求身份失效（与是否保留纵断面采样解耦）。 */
    private void invalidateRequestIdentity() {
        networkEditVersion++;
        activePreviewRequest = null;
        lastPublishedPreviewRequest = null;
        cancelPreviewJobSilently();
    }

    /**
     * 使建造预览过期，但保留 {@link #lastEdgeResults} 供纵断面编辑器继续使用。
     */
    public void markBuildPreviewStalePreservingProfile() {
        invalidateRequestIdentity();
        boolean hadBuildPreview = lastGenerationResult != null;
        lastGenerationResult = null;
        lastNetworkGenerationResult = null;
        previewNetwork = null;
        clearGhostBlocksSafely();
        if (hadBuildPreview || hasProfileSampling()) {
            previewNeedsRecalc = true;
            bumpOverviewChartCache();
            LOGGER.debug("纵断面/交叉口编辑：建造预览已标记过期，保留地形纵断面采样");
        }
    }

    /**
     * 使预览完全失效（在网络结构/地形相关变更时调用）。
     * 同时清除虚影，避免界面上仍显示与当前路网不一致的投影。
     */
    public void invalidatePreview() {
        invalidateRequestIdentity();
        boolean hadPreview = lastGenerationResult != null || !lastEdgeResults.isEmpty();
        clearProfileSamplingState();
        lastNetworkGenerationResult = null;
        lastGenerationResult = null;
        previewNetwork = null;
        clearGhostBlocksSafely();
        lastPreviewTerrainFingerprint = 0L;
        previewWorldKey = "";
        previewWorldTerrainEpoch = 0L;
        RoadCorridorTerrainPrefetch.clearPreviewConstructionChunks();
        pendingTerrainPrefetchRefresh = null;
        pendingFullPreviewTerrainRefresh = false;
        if (hadPreview) {
            previewNeedsRecalc = true;
            LOGGER.debug("网络已变更，预览结果与虚影已失效");
            status.info(PlotI18n.tr("plugin.road.preview_invalidated"));
        }
        bumpTerrainRevision();
    }

    public void buildRoadInWorld() {
        if (hasPendingNetworkEdit()) {
            status.error(PlotI18n.tr("plugin.road.build_blocked_pending_edit"));
            return;
        }
        if ((lastPublishedPreviewRequest != null && !isPreviewRequestStillValid(lastPublishedPreviewRequest))
                || !previewTerrainEpochMatchesCurrent()) {
            invalidatePreview();
            status.error(PlotI18n.tr("plugin.road.build_blocked_stale_preview"));
            return;
        }
        if (!isBuildPreviewCurrent()) {
            status.error(PlotI18n.tr("plugin.road.build_blocked_stale_preview"));
            return;
        }
        if (lastGenerationResult == null || lastGenerationResult.placementRecords.isEmpty()) {
            status.warning(PlotI18n.tr("plugin.road.build_no_blocks"));
            return;
        }
        if (lastNetworkGenerationResult != null && lastNetworkGenerationResult.hasPartialFailure()) {
            status.error(PlotI18n.tr("plugin.road.build_blocked_partial_generation"));
            return;
        }
        if (com.plot.plugin.road.pipeline.corridor.FinalPlacementAcceptanceValidator
                .hasBlockingIssues(lastGenerationResult)) {
            status.error(PlotI18n.tr("plugin.road.build_blocked_partial_generation"));
            return;
        }
        if (previewNetwork != null
                && RoadNetworkEngineeringValidator.analyzePreGeneration(
                    previewNetwork, validationElevationBounds()).blocksBuild()) {
            invalidatePreview();
            status.error(PlotI18n.tr("plugin.road.build_blocked_validation"));
            return;
        }

        com.plot.api.world.PlacementReadiness readiness =
            host.projection().checkWorldModificationReadiness();
        if (!readiness.ready()) {
            status.error(readiness.message());
            return;
        }

        if (host.placement().isBusy() || !host.commands().editsAllowed() || host.commands().isInTransaction()) {
            status.warning(PlotI18n.tr("plugin.road.build_in_progress_wait"));
            return;
        }
        if (!previewWorldMatchesCurrent()) {
            invalidatePreview();
            status.error(PlotI18n.tr("plugin.road.build_blocked_world_changed"));
            return;
        }

        RoadPlacementVisibility.Analysis visibility = analyzeRoadVisibility();
        if (visibility != null && visibility.requiresWarning()) {
            LOGGER.warn("道路落地范围超出当前摄像机视野: {}", visibility.status());
        }

        List<BlockRecord> records =
            new ArrayList<>(lastGenerationResult.placementRecords.values());
        GenerateRoadCommand command = new GenerateRoadCommand(records, host.projection(), host.placement());
        // 进度由工具栏「施工进度」条展示，不再刷顶栏「正在放置道路方块」。
        status.clear();
        host.commands().schedulePlacement(command, command::executeScheduled, recordPlacement -> {
            GenerateRoadCommand.ExecutionResult result = command.getLastExecutionResult();
            if (result != null && result.cancelled()) {
                if (command.hasAppliedRecords()) {
                    recordPlacement.run();
                    status.warning(PlotI18n.tr(
                        "plugin.road.build_cancelled_undoable",
                        command.getAppliedRecordCount(),
                        result.total()));
                } else {
                    status.warning(PlotI18n.tr("plugin.road.build_cancelled", result.success(), result.total()));
                }
                clearPreview();
                return;
            }
            if (command.hasAppliedRecords()) {
                recordPlacement.run();
                RoadCorridorTerrainPrefetch.notifyWorldTerrainChanged();
            }
            applyBuildResultStatus(result);
            clearPreview();
        });
    }

    private void applyBuildResultStatus(GenerateRoadCommand.ExecutionResult result) {
        if (result == null || result.total() == 0) {
            status.warning(PlotI18n.tr("plugin.road.build_no_blocks"));
            return;
        }
        if (result.cancelled()) {
            if (result.success() > 0) {
                status.warning(PlotI18n.tr(
                    "plugin.road.build_cancelled_undoable", result.success(), result.total()));
            } else {
                status.warning(PlotI18n.tr("plugin.road.build_cancelled", result.success(), result.total()));
            }
            return;
        }
        if (result.isFullSuccess()) {
            status.success(PlotI18n.tr("plugin.road.build_success", result.success()));
            return;
        }
        if (result.isTotalFailure()) {
            status.error(PlotI18n.tr("plugin.road.build_failed", result.total()));
            return;
        }
        status.warning(PlotI18n.tr(
            "plugin.road.build_partial_undoable",
            result.success(),
            result.total(),
            result.failed()));
    }

    private void applyProfileSamplingState(RoadNetworkGenerator.ProfileSamplingResult sampling) {
        lastProfileNetwork = sampling.profileNetwork();
        lastEdgeResults = new LinkedHashMap<>(sampling.edgeResults());
        lastNodeElevations = new LinkedHashMap<>(sampling.nodeElevations());
        lastRoadProfiles = new LinkedHashMap<>(sampling.roadProfiles());
        bumpOverviewChartCache();
    }

    private void applyProfileSamplingState(RoadNetworkGenerator.PreviewResult previewResult) {
        lastProfileNetwork = previewResult.profileNetwork();
        lastEdgeResults = new LinkedHashMap<>(previewResult.edgeResults());
        lastNodeElevations = new LinkedHashMap<>(previewResult.nodeElevations());
        lastRoadProfiles = new LinkedHashMap<>(previewResult.roadProfiles());
        bumpOverviewChartCache();
    }

    private RoadElevationBounds validationElevationBounds() {
        if (offlinePreviewTerrainHooks != null && networkGenerator != null) {
            return RoadElevationBoundsResolver.resolveClientWorld(networkGenerator.coordinateTransformer());
        }
        return RoadElevationBoundsResolver.resolveClientWorld(host.coordinates());
    }

    private void clearProfileSamplingState() {
        lastProfileNetwork = null;
        lastEdgeResults = Collections.emptyMap();
        lastNodeElevations = Collections.emptyMap();
        lastRoadProfiles = Collections.emptyMap();
        bumpOverviewChartCache();
        // Level-1 地形缓存按几何指纹惰性失效，不随建造预览清空而抹掉。
    }

    private void clearGhostBlocksSafely() {
        try {
            com.plot.api.world.IGhostBlockService ghostBlockManager = host.ghosts();
            if (ghostBlockManager != null) {
                ghostBlockManager.clearGhostBlocks(GhostBlockOwners.ROAD);
            }
        } catch (IllegalStateException e) {
            // 逻辑侧 PluginContext 无世界服务时跳过虚影清理
            LOGGER.debug("跳过虚影清理（无世界服务）: {}", e.toString());
        }
    }
}
