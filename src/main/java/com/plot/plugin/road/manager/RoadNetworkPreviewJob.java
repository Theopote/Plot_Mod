package com.plot.plugin.road.manager;

import com.plot.core.terrain.TerrainSampler;
import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.RoadNetworkPreviewSession;
import com.plot.plugin.road.async.CapturedWorldBlockSnapshot;
import com.plot.plugin.road.async.RoadPreviewAsyncExecutor;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.async.RoadPreviewFrameDiagnostics;
import com.plot.plugin.road.async.RoadPreviewRequest;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCaptureCoordinator;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness;
import com.plot.plugin.road.terrain.snapshot.SnapshotTerrainSampler;
import com.plot.plugin.ui.PluginJobProgressUi;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

/**
 * 路网预览混合异步/分帧 job：
 * <ul>
 *   <li>Phase 2.6.4.2A 已将 100% 线程安全、零实时 World 访问的计算（施工足迹、交叉协调与物化、纵断面图表装配、
 *       经 {@link CapturedWorldBlockSnapshot} 隔离的全网合并、Ghost 纯批次数据转换）迁移至单后台有界工作线程；</li>
 *   <li>依赖实时 {@code World} 的地形采样与单边/路口生成继续在客户端主线程分帧推进（待 Phase 2.6.4.2B 安全地形快照后迁移）；</li>
 *   <li>主线程绝不阻塞等待后台结果，每帧非阻塞消费已完成回调并执行统一 {@code RoadPreviewRequestValidity} 门禁校验。</li>
 * </ul>
 */
public final class RoadNetworkPreviewJob {

    private static final Logger LOGGER = LoggerFactory.getLogger("Plot/RoadPreviewJob");
    static final int PREPARE_WORK_UNITS = 1;
    static final long CONNECTIVITY_BUDGET_NANOS = 8_000_000L;

    public enum Phase {
        PENDING,
        PREPARING,
        EDGES,
        /** 路口铺装先于壳层，便于顶衬读取权威高程场。 */
        JUNCTIONS,
        CONNECTIVITY,
        AGGREGATING,
        PROJECTING,
        COMPLETED,
        CANCELLED,
        FAILED
    }

    private final RoadNetwork sourceNetwork;
    private final RoadPreviewRequest request;
    private final RoadPreviewCancellationToken cancellationToken;
    private final RoadPreviewFrameDiagnostics diagnostics;
    private final boolean autoProjectGhosts;
    private final RoadPreviewManager manager;
    private final RoadNetworkGenerator networkGenerator;
    private final long startWorldTerrainEpoch;
    private final String startWorldKey;

    private Phase phase = Phase.PENDING;
    private RoadNetworkPreviewSession session;
    private volatile boolean cancelled;
    private boolean waitingBackgroundTopology;
    private boolean waitingBackgroundElevation;
    private boolean waitingBackgroundEdges;
    private boolean waitingBackgroundJunctions;
    private boolean waitingBackgroundConnectivity;
    private boolean waitingBackgroundAggregation;
    private boolean waitingBackgroundGhostPrep;
    private final java.util.concurrent.atomic.AtomicInteger backgroundEdgesProgress =
        new java.util.concurrent.atomic.AtomicInteger(0);
    private final java.util.concurrent.atomic.AtomicInteger backgroundJunctionsProgress =
        new java.util.concurrent.atomic.AtomicInteger(0);
    private final java.util.concurrent.atomic.AtomicInteger backgroundConnectivityProgress =
        new java.util.concurrent.atomic.AtomicInteger(0);
    private String captureDimensionId = "";
    private long lastBackgroundJunctionInputNanos;
    private long lastBackgroundJunctionDeliveryNanos;
    private long lastBackgroundJunctionComputeNanos;
    private long lastBackgroundConnectivityInputNanos;
    private long lastBackgroundConnectivityDeliveryNanos;
    private long lastBackgroundShellNanos;
    private long lastBackgroundConnectivityNanos;
    private long lastBackgroundValidationNanos;
    private long lastBackgroundOverburdenStripNanos;
    private long lastBackgroundIndexBuildNanos;
    private long lastBackgroundJunctionValidateNanos;
    private long lastBackgroundAcceptanceNanos;
    private boolean validatedInBackground;
    private String terminalFailureReason = "";
    private boolean usingSnapshotPipeline;
    private RoadNetworkGenerator.PreparedPreviewTopology preparedTopology;
    private RoadTerrainCaptureCoordinator captureCoordinator;
    private RoadNetworkGenerator.PreparedElevationResult preparedElevation;
    private TerrainSampler cachedLiveCaptureSampler;
    private RoadTerrainSnapshotDiagnostics.VoxelFlagsReader cachedLiveVoxelReader;
    private int ghostProcessed;
    private int ghostTotal;

    RoadNetworkPreviewJob(
            RoadNetwork sourceNetwork,
            boolean autoProjectGhosts,
            RoadNetworkGenerator networkGenerator,
            RoadPreviewManager manager) {
        this(sourceNetwork, null, null, autoProjectGhosts, networkGenerator, manager);
    }

    RoadNetworkPreviewJob(
            RoadNetwork sourceNetwork,
            RoadPreviewRequest request,
            RoadPreviewFrameDiagnostics diagnostics,
            boolean autoProjectGhosts,
            RoadNetworkGenerator networkGenerator,
            RoadPreviewManager manager) {
        this.sourceNetwork = sourceNetwork;
        this.request = request;
        this.cancellationToken = request != null ? request.cancellationToken() : new RoadPreviewCancellationToken();
        this.diagnostics = diagnostics != null
            ? diagnostics
            : new RoadPreviewFrameDiagnostics(request != null ? request.requestSeq() : 0L);
        this.autoProjectGhosts = autoProjectGhosts;
        this.networkGenerator = request != null && networkGenerator != null
            ? request.createIsolatedGenerator(
                BlockProjectionHandler.getInstance(),
                networkGenerator.incrementalCache())
            : networkGenerator;
        this.manager = manager;
        this.startWorldTerrainEpoch = request != null
            ? request.terrainEpoch()
            : RoadCorridorTerrainPrefetch.worldTerrainEpoch();
        this.startWorldKey = request != null && !request.worldSessionKey().isEmpty()
            ? request.worldSessionKey()
            : (manager != null ? manager.currentWorldKey() : "");
    }

    public RoadPreviewRequest request() {
        return request;
    }

    public RoadPreviewCancellationToken cancellationToken() {
        return cancellationToken;
    }

    public RoadPreviewFrameDiagnostics diagnostics() {
        return diagnostics;
    }

    public long startWorldTerrainEpoch() {
        return startWorldTerrainEpoch;
    }

    public String startWorldKey() {
        return startWorldKey;
    }

    /** Phase 2.6.4.2B.3 (B3-03 / B3-08): 暴露当前地形采集协调器与预览会话（供诊断及专项测试验收）。 */
    public RoadTerrainCaptureCoordinator captureCoordinator() {
        return captureCoordinator;
    }

    public RoadNetworkPreviewSession sessionForTest() {
        return session;
    }

    public boolean isUsingSnapshotPipeline() {
        return usingSnapshotPipeline;
    }

    public String captureStageMessage() {
        return captureCoordinator != null ? captureCoordinator.userStatusMessage() : "";
    }

    public String terminalFailureReason() {
        return terminalFailureReason;
    }

    public boolean isWaitingBackgroundEdges() {
        return waitingBackgroundEdges;
    }

    public boolean isWaitingBackgroundJunctions() {
        return waitingBackgroundJunctions;
    }

    public boolean isWaitingBackgroundConnectivity() {
        return waitingBackgroundConnectivity;
    }

    public long lastBackgroundJunctionInputNanos() {
        return lastBackgroundJunctionInputNanos;
    }

    public long lastBackgroundJunctionDeliveryNanos() {
        return lastBackgroundJunctionDeliveryNanos;
    }

    public long lastBackgroundJunctionComputeNanos() {
        return lastBackgroundJunctionComputeNanos;
    }

    public long lastBackgroundConnectivityInputNanos() {
        return lastBackgroundConnectivityInputNanos;
    }

    public long lastBackgroundConnectivityDeliveryNanos() {
        return lastBackgroundConnectivityDeliveryNanos;
    }

    public long lastBackgroundShellNanos() {
        return lastBackgroundShellNanos;
    }

    public long lastBackgroundConnectivityNanos() {
        return lastBackgroundConnectivityNanos;
    }

    public long lastBackgroundValidationNanos() {
        return lastBackgroundValidationNanos;
    }

    public long lastBackgroundOverburdenStripNanos() {
        return lastBackgroundOverburdenStripNanos;
    }

    public long lastBackgroundIndexBuildNanos() {
        return lastBackgroundIndexBuildNanos;
    }

    public long lastBackgroundJunctionValidateNanos() {
        return lastBackgroundJunctionValidateNanos;
    }

    public long lastBackgroundAcceptanceNanos() {
        return lastBackgroundAcceptanceNanos;
    }

    public boolean isValidatedInBackground() {
        return validatedInBackground;
    }

    public void tick() {
        if (isTerminalPhase()) {
            return;
        }
        // BEP05: 计时边界从 tick() 最顶部开始，完整覆盖有效性门禁、地形世代校验、世界检查与阶段推进
        long tickStarted = System.nanoTime();
        boolean terminalAfterTick = false;
        try {
            if (captureCoordinator != null) {
                RoadTerrainCaptureCoordinator.Stage capStage = captureCoordinator.stage();
                if (capStage == RoadTerrainCaptureCoordinator.Stage.UNLOADED_CHUNK
                        || capStage == RoadTerrainCaptureCoordinator.Stage.BUDGET_EXCEEDED
                        || capStage == RoadTerrainCaptureCoordinator.Stage.FAILED) {
                    finishAsFailed("terrain-capture-" + capStage.name().toLowerCase(), null);
                    terminalAfterTick = true;
                    return;
                }
            }
            if (cancelled || cancellationToken.isCancelled()) {
                finishAsCancelled("job-cancelled", false);
                terminalAfterTick = true;
                return;
            }
            // APB03 / TCA01 / TCA03: 统一请求有效性校验（地形世代、世界会话、项目、编辑/配置/投影版本）
            if (request != null && manager != null && !manager.isPreviewRequestStillValid(request)) {
                finishAsCancelled("request-invalidated", true);
                terminalAfterTick = true;
                return;
            }
            if (RoadCorridorTerrainPrefetch.worldTerrainEpoch() != startWorldTerrainEpoch
                    || (!startWorldKey.isEmpty() && manager != null && !startWorldKey.equals(manager.currentWorldKey()))) {
                finishAsCancelled("terrain-or-world-changed", true);
                terminalAfterTick = true;
                return;
            }

            World world = RoadNetworkGenerator.getClientWorld();
            boolean hasOfflineHooks = manager != null && manager.offlinePreviewTerrainHooks() != null;
            if ((world == null && !hasOfflineHooks) || networkGenerator == null) {
                finishAsFailed("world-unavailable", null);
                terminalAfterTick = true;
                return;
            }

            switch (phase) {
                case PENDING -> tickPending(world);
                case PREPARING -> tickPrepare(world);
                case EDGES -> tickEdges();
                case JUNCTIONS -> tickJunctions();
                case CONNECTIVITY -> tickConnectivity();
                case AGGREGATING -> tickAggregate();
                case PROJECTING -> tickProjecting();
                default -> {
                }
            }
            terminalAfterTick = isTerminalPhase();
        } catch (CancellationException ce) {
            // APB06 / B41-05: 明确区分协作取消与普通生成失败
            finishAsCancelled("cooperative-cancel", false);
            terminalAfterTick = true;
        } catch (Throwable t) {
            finishAsFailed(t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName(), t);
            terminalAfterTick = true;
        } finally {
            diagnostics.recordTick(System.nanoTime() - tickStarted);
            if (terminalAfterTick && manager != null) {
                // Section 11: 最后一次 Tick 记入后再更新最终诊断快照
                manager.recordFinalPreviewDiagnostics(this);
            }
        }
    }

    private void tickPending(World world) {
        if (waitingBackgroundTopology) {
            return;
        }
        if (request != null && request.isBackgroundEligible() && manager != null) {
            waitingBackgroundTopology = true;
            RoadNetwork netCopy = request.networkSnapshotCopy();
            var coords = request.coordinateSnapshot();
            var cfgCopy = request.configSnapshotCopy();
            boolean accepted = manager.previewAsyncExecutor().submitLatest(
                request.requestSeq(),
                cancellationToken,
                tok -> RoadNetworkGenerator.preparePreviewTopologyPure(netCopy, coords, cfgCopy, tok),
                this::onBackgroundTopologyDelivered);
            if (!accepted) {
                waitingBackgroundTopology = false;
                finishAsCancelled("topology-submit-rejected");
            }
            return;
        }
        // 非后台资格坐标服务回退主线程安全路径
        LOGGER.warn("道路预览未满足后台冻结资格，回退主线程同步路径: requestSeq={}, backgroundEligible={}, coordClass={}",
            request != null ? request.requestSeq() : -1L,
            request != null && request.isBackgroundEligible(),
            networkGenerator != null && networkGenerator.coordinateTransformer() != null
                ? networkGenerator.coordinateTransformer().getClass().getName()
                : "null");
        RoadNetwork targetNet = request != null ? request.networkSnapshotCopy() : sourceNetwork;
        long fpT0 = System.nanoTime();
        RoadCorridorTerrainPrefetch.registerInflightPreviewConstructionChunks(
            manager != null ? manager.resolveDimensionIdForJob(world) : "",
            RoadCorridorTerrainPrefetch.computeConservativeNetworkChunkFootprint(
                targetNet, networkGenerator.coordinateTransformer(), networkGenerator.getConfig(), 1));
        diagnostics.recordChunkFootprint(System.nanoTime() - fpT0);
        long bsT0 = System.nanoTime();
        session = networkGenerator.beginPreviewSession(targetNet, world);
        diagnostics.recordBeginSession(System.nanoTime() - bsT0);
        if (!session.isValid()) {
            finishAsFailed("invalid-session-fallback", null);
            return;
        }
        if (request != null && request.incrementalCacheClearEpoch() >= 0L) {
            session.bindIncrementalCacheClearEpoch(request.incrementalCacheClearEpoch());
        }
        session.bindCancellationToken(cancellationToken);
        session.bindFrameDiagnostics(diagnostics);
        phase = Phase.PREPARING;
        if (manager != null) {
            manager.updatePreviewJobProgress(this);
        }
    }

    private void onBackgroundTopologyDelivered(
            RoadPreviewAsyncExecutor.CompletedTask<RoadNetworkGenerator.PreparedPreviewTopology> done) {
        long deliverT0 = System.nanoTime();
        waitingBackgroundTopology = false;
        diagnostics.recordBackgroundTask(done.queueNanos(), done.computeNanos());
        if (cancelled || cancellationToken.isCancelled() || phase != Phase.PENDING) {
            return;
        }
        if (request != null && manager != null && !manager.isPreviewRequestStillValid(request)) {
            finishAsCancelled("stale-topology-delivery");
            return;
        }
        if (!done.isSuccess() || done.result() == null) {
            if (done.cancelled()) {
                finishAsCancelled("topology-cancelled");
            } else {
                finishAsFailed("topology-failed", done.failure());
            }
            return;
        }
        World world = RoadNetworkGenerator.getClientWorld();
        boolean hasOfflineHooks = manager != null && manager.offlinePreviewTerrainHooks() != null;
        if (world == null && !hasOfflineHooks) {
            finishAsFailed("world-unavailable-after-topology", null);
            return;
        }
        RoadNetworkGenerator.PreparedPreviewTopology topo = done.result();
        diagnostics.recordChunkFootprint(topo.footprintNanos());
        diagnostics.recordBeginSession(topo.materializeNanos());
        String dimId = hasOfflineHooks
            ? (manager.offlinePreviewTerrainHooks().dimensionId() != null
                ? manager.offlinePreviewTerrainHooks().dimensionId()
                : "")
            : (manager != null ? manager.resolveDimensionIdForJob(world) : "");
        RoadCorridorTerrainPrefetch.registerInflightPreviewConstructionChunks(
            dimId,
            topo.conservativeConstructionChunks());
        this.captureDimensionId = dimId;

        // Phase 2.6.4.2B.3 (B3-03 / TSC01 / TSC05):
        // 若当前世界地形上下文完整有效，接入两级分帧地形快照 + 后台纯内存全网标高求解子流程
        RoadTerrainSnapshotReadiness.ProductionContext initialCtx =
            manager != null ? manager.currentTerrainProductionContext(world) : null;
        if (request != null && manager != null && initialCtx != null && initialCtx.isCompleteAndValid()) {
            LOGGER.info("道路预览进入两级不可变地形快照 + 后台 Worker 管线: requestSeq={}, world={}, dim={}, epoch={}",
                request.requestSeq(), initialCtx.worldSessionKey(), initialCtx.dimensionId(), initialCtx.currentTerrainEpoch());
            this.preparedTopology = topo;
            this.usingSnapshotPipeline = true;
            this.captureCoordinator = new RoadTerrainCaptureCoordinator(manager.previewAsyncExecutor());
            this.captureCoordinator.attachCrossRequestTracker(manager.terrainBudgetTracker());
            // BJG01: L1/L2 规划交付后、首次真实世界读取之前立刻将新增依赖区块（含邻域）注册到在途保护集
            this.captureCoordinator.setPlannedChunksRegistrationCallback(chunks ->
                RoadCorridorTerrainPrefetch.expandInflightPreviewConstructionChunks(captureDimensionId, chunks));
            long captureSeq = captureCoordinator.startCaptureForRequest(
                request,
                topo.generationNetwork(),
                () -> manager.currentTerrainProductionContext(RoadNetworkGenerator.getClientWorld()),
                () -> manager.isPreviewRequestStillValid(request));
            if (captureSeq <= 0L) {
                releaseCaptureResources("capture-start-rejected", false);
                finishAsCancelled("capture-start-rejected");
                return;
            }
            phase = Phase.PREPARING;
            diagnostics.recordMainThreadDelivery(System.nanoTime() - deliverT0);
            manager.updatePreviewJobProgress(this);
            return;
        }

        LOGGER.warn("道路预览地形快照上下文未就绪，回退主线程同步路径: requestSeq={}, initialCtx={}",
            request != null ? request.requestSeq() : -1L, initialCtx);
        if (world == null) {
            finishAsFailed("world-unavailable-legacy-fallback", null);
            return;
        }
        session = networkGenerator.beginPreviewSessionFromPreparedTopology(
            request != null ? request.networkSnapshotCopy() : sourceNetwork,
            topo,
            world,
            request != null ? request.incrementalCacheClearEpoch() : -1L);
        if (!session.isValid()) {
            finishAsFailed("invalid-session-from-topology", null);
            return;
        }
        session.bindCancellationToken(cancellationToken);
        session.bindFrameDiagnostics(diagnostics);
        phase = Phase.PREPARING;
        diagnostics.recordMainThreadDelivery(System.nanoTime() - deliverT0);
        if (manager != null) {
            manager.updatePreviewJobProgress(this);
        }
    }

    private void tickPrepare(World world) {
        if (!usingSnapshotPipeline) {
            networkGenerator.preparePreviewSession(session);
            if (cancellationToken.isCancelled()) {
                finishAsCancelled("cancelled-in-prepare");
                return;
            }
            phase = Phase.EDGES;
            if (manager != null) {
                manager.updatePreviewJobProgress(this);
            }
            return;
        }
        if (captureCoordinator == null) {
            finishAsFailed("missing-capture-coordinator", null);
            return;
        }
        // TSC06: 控制线程交付与世界线程分帧采集边界清晰
        captureCoordinator.drainControlThreadDeliveries();
        if (waitingBackgroundElevation) {
            return;
        }
        RoadTerrainCaptureCoordinator.Stage stage = captureCoordinator.stage();
        switch (stage) {
            case PENDING, COLUMN_PLANNING, COLUMN_VALIDATING, VOLUME_PLANNING, VOLUME_VALIDATING -> {
                // 非阻塞等待后台规划或冻结指纹交付
            }
            case COLUMN_CAPTURING, VOLUME_CAPTURING -> {
                ensureLiveCaptureAdapters(world);
                if (cachedLiveCaptureSampler == null || cachedLiveVoxelReader == null) {
                    finishAsFailed("capture-adapters-unavailable", null);
                    return;
                }
                captureCoordinator.stepWorldCaptureOnly(cachedLiveCaptureSampler, cachedLiveVoxelReader);
            }
            case COLUMN_READY -> {
                if (preparedElevation == null) {
                    // BGE03: 将 L1 实际采集覆盖区块并入在途地形失效保护集合
                    RoadCorridorTerrainPrefetch.expandInflightPreviewConstructionChunks(
                        captureDimensionId, captureCoordinator.capturedChunkKeys());
                    // TSC04: 消费一级采样器前再次校验实时上下文与门禁
                    SnapshotTerrainSampler l1Sampler = captureCoordinator.validatedColumnSamplerOrNull();
                    if (l1Sampler == null || preparedTopology == null) {
                        finishAsCancelled("l1-sampler-invalidated");
                        return;
                    }
                    // BJG02: 先完成全部输入捕获，再申请租约并在 try/finally 中原子移交执行器
                    RoadNetwork topoNet = preparedTopology.generationNetwork();
                    var cfgCopy = request.configSnapshotCopy();
                    var coords = request.coordinateSnapshot();
                    waitingBackgroundElevation = true;
                    boolean accepted = submitWithSnapshotLease(
                        "elevation",
                        tok -> RoadNetworkGenerator.prepareElevationPure(topoNet, cfgCopy, coords, l1Sampler, tok),
                        this::onBackgroundElevationDelivered);
                    if (!accepted) {
                        waitingBackgroundElevation = false;
                        finishAsCancelled("elevation-submit-rejected");
                    }
                }
            }
            case GENERATION_READY -> {
                // BGE03: 将 L1+L2 实际采集覆盖区块并入在途地形失效保护集合
                RoadCorridorTerrainPrefetch.expandInflightPreviewConstructionChunks(
                    captureDimensionId, captureCoordinator.capturedChunkKeys());
                SnapshotTerrainSampler genSampler = captureCoordinator.validatedGenerationSamplerOrNull();
                if (genSampler == null || preparedTopology == null || preparedElevation == null) {
                    finishAsCancelled("generation-sampler-invalidated");
                    return;
                }
                // B3-02 / B3-03: 直接复用后台 PreparedElevationResult 进入 EDGES，零重复 Prepare 求解
                session = networkGenerator.beginPreviewSessionFromPreparedElevation(
                    request.networkSnapshotCopy(),
                    preparedTopology,
                    preparedElevation,
                    genSampler,
                    request.incrementalCacheClearEpoch());
                if (!session.isValid()) {
                    finishAsFailed("invalid-prepared-session", null);
                    return;
                }
                session.bindCancellationToken(cancellationToken);
                session.bindFrameDiagnostics(diagnostics);
                preparedTopology = null;
                preparedElevation = null;
                cachedLiveCaptureSampler = null;
                cachedLiveVoxelReader = null;
                phase = Phase.EDGES;
                if (manager != null) {
                    manager.updatePreviewJobProgress(this);
                }
            }
            case CANCELLED, INVALIDATED -> finishAsCancelled(
                "terrain-capture-" + stage.name().toLowerCase(),
                stage == RoadTerrainCaptureCoordinator.Stage.INVALIDATED);
            case UNLOADED_CHUNK, BUDGET_EXCEEDED, FAILED ->
                finishAsFailed("terrain-capture-" + stage.name().toLowerCase(), null);
            case IDLE -> finishAsFailed("terrain-capture-idle", null);
        }
    }

    private void ensureLiveCaptureAdapters(World world) {
        if (cachedLiveCaptureSampler != null && cachedLiveVoxelReader != null) {
            return;
        }
        var hooks = manager != null ? manager.offlinePreviewTerrainHooks() : null;
        if (hooks != null) {
            if (cachedLiveCaptureSampler == null && hooks.liveSamplerSupplier() != null) {
                cachedLiveCaptureSampler = hooks.liveSamplerSupplier().get();
            }
            if (cachedLiveVoxelReader == null && hooks.voxelReaderSupplier() != null) {
                cachedLiveVoxelReader = hooks.voxelReaderSupplier().get();
            }
            return;
        }
        if (world != null) {
            if (cachedLiveCaptureSampler == null) {
                cachedLiveCaptureSampler = networkGenerator.createTerrainSampler(world);
            }
            if (cachedLiveVoxelReader == null) {
                cachedLiveVoxelReader = RoadTerrainSnapshotDiagnostics.singleReadFromWorld(world);
            }
        }
    }

    private void onBackgroundElevationDelivered(
            RoadPreviewAsyncExecutor.CompletedTask<RoadNetworkGenerator.PreparedElevationResult> done) {
        long deliverT0 = System.nanoTime();
        waitingBackgroundElevation = false;
        diagnostics.recordBackgroundTask(done.queueNanos(), done.computeNanos());
        if (cancelled || cancellationToken.isCancelled() || phase != Phase.PREPARING || captureCoordinator == null) {
            releaseCaptureResources("stale-elevation-delivery", false);
            return;
        }
        if (request != null && manager != null && !manager.isPreviewRequestStillValid(request)) {
            finishAsCancelled("stale-elevation-delivery");
            return;
        }
        if (!done.isSuccess() || done.result() == null) {
            if (done.cancelled()) {
                finishAsCancelled("elevation-cancelled", false);
            } else {
                finishAsFailed("elevation-failed", done.failure());
            }
            return;
        }
        this.preparedElevation = done.result();
        // BEP01: 触发二级体素规划时同时传递 PreparedElevationResult 中的权威 synchronizedGenerationNetwork 与节点标高
        boolean volumeStarted = captureCoordinator.beginVolumeStage(preparedElevation);
        diagnostics.recordMainThreadDelivery(System.nanoTime() - deliverT0);
        if (!volumeStarted) {
            RoadTerrainCaptureCoordinator.Stage s = captureCoordinator.stage();
            if (s == RoadTerrainCaptureCoordinator.Stage.CANCELLED
                    || s == RoadTerrainCaptureCoordinator.Stage.INVALIDATED) {
                finishAsCancelled("volume-start-" + s.name().toLowerCase(),
                    s == RoadTerrainCaptureCoordinator.Stage.INVALIDATED);
            } else {
                finishAsFailed("volume-start-rejected", null);
            }
            return;
        }
        if (manager != null) {
            manager.updatePreviewJobProgress(this);
        }
    }

    private void tickEdges() {
        // Phase 2.6.4.2B.4.1 (B41-03 / B41-04 / B41-07):
        // 基于 GENERATION_READY 不可变两级快照在后台单 Worker 线程按原顺序生成全部道路边，彻底消除主线程长边卡顿。
        if (usingSnapshotPipeline && request != null && request.isBackgroundEligible() && manager != null) {
            if (waitingBackgroundEdges) {
                return;
            }
            if (session == null || !session.isValid()) {
                finishAsFailed("invalid-session-before-edges", null);
                return;
            }
            // BJG02: 先捕获全部后台输入，再申请租约并在 try/finally 中原子移交执行器
            backgroundEdgesProgress.set(0);
            RoadNetworkGenerator.BackgroundEdgeInput edgeInput =
                RoadNetworkGenerator.captureBackgroundEdgeInput(session);
            var cfgCopy = request.configSnapshotCopy();
            var coords = request.coordinateSnapshot();
            waitingBackgroundEdges = true;
            boolean accepted = submitWithSnapshotLease(
                "edges",
                tok -> RoadNetworkGenerator.generateEdgesPure(
                    edgeInput,
                    cfgCopy,
                    coords,
                    tok,
                    backgroundEdgesProgress),
                this::onBackgroundEdgesDelivered);
            if (!accepted) {
                waitingBackgroundEdges = false;
                finishAsCancelled("edges-submit-rejected", false);
            }
            return;
        }
        networkGenerator.tickPreviewSessionEdges(session, RoadNetworkGenerator.PREVIEW_EDGES_PER_TICK, 8_000_000L);
        if (cancellationToken.isCancelled()) {
            finishAsCancelled("cancelled-in-edges", false);
            return;
        }
        if (manager != null) {
            manager.updatePreviewJobProgress(this);
        }
        if (!session.hasMoreEdges()) {
            phase = Phase.JUNCTIONS;
        }
    }

    private void onBackgroundEdgesDelivered(
            RoadPreviewAsyncExecutor.CompletedTask<RoadNetworkGenerator.PreparedEdgesResult> done) {
        long deliverT0 = System.nanoTime();
        waitingBackgroundEdges = false;
        diagnostics.recordBackgroundTask(done.queueNanos(), done.computeNanos());
        if (cancelled || cancellationToken.isCancelled() || phase != Phase.EDGES) {
            releaseCaptureResources("stale-edges-delivery", false);
            releaseSessionIfOwnedByMainThread();
            return;
        }
        if (request != null && manager != null && !manager.isPreviewRequestStillValid(request)) {
            finishAsCancelled("stale-edges-delivery", true);
            return;
        }
        if (RoadCorridorTerrainPrefetch.worldTerrainEpoch() != startWorldTerrainEpoch
                || (!startWorldKey.isEmpty() && manager != null && !startWorldKey.equals(manager.currentWorldKey()))) {
            finishAsCancelled("terrain-or-world-changed-edges-delivery", true);
            return;
        }
        if (!done.isSuccess() || done.result() == null) {
            if (done.cancelled()) {
                finishAsCancelled("edges-cancelled", false);
            } else {
                // B41-06: 包括 IncompleteTerrainSnapshotException 在内一律 fail-closed，绝不发布残缺预览
                finishAsFailed("edges-failed", done.failure());
            }
            return;
        }
        networkGenerator.applyPreparedEdgesToSession(session, done.result());
        phase = Phase.JUNCTIONS;
        diagnostics.recordMainThreadDelivery(System.nanoTime() - deliverT0);
        if (manager != null) {
            manager.updatePreviewJobProgress(this);
        }
    }

    private void tickJunctions() {
        // Phase 2.6.4.2B.4.2 (B42-02 / B42-03 / B42-04 / B42-07):
        // 基于 GENERATION_READY 不可变两级快照在后台单 Worker 按原有顺序生成全部路口与倒圆角，
        // 避免主线程路口生成尖峰；零复制大型道路边体素结果，交付后进入现有 CONNECTIVITY。
        if (usingSnapshotPipeline && request != null && request.isBackgroundEligible() && manager != null) {
            if (waitingBackgroundJunctions) {
                return;
            }
            if (session == null || !session.isValid()) {
                finishAsFailed("invalid-session-before-junctions", null);
                return;
            }
            if (!session.hasMoreJunctions()) {
                networkGenerator.applyPreparedJunctionsToSession(
                    session, RoadNetworkGenerator.PreparedJunctionsResult.empty());
                phase = Phase.CONNECTIVITY;
                if (manager != null) {
                    manager.updatePreviewJobProgress(this);
                }
                return;
            }
            // BJG02: 先构造输入，再申请租约并在 try/finally 中原子移交执行器
            backgroundJunctionsProgress.set(0);
            long inputT0 = System.nanoTime();
            RoadNetworkGenerator.BackgroundJunctionInput junctionInput =
                RoadNetworkGenerator.captureBackgroundJunctionInput(session);
            lastBackgroundJunctionInputNanos = System.nanoTime() - inputT0;
            var cfgCopy = request.configSnapshotCopy();
            var coords = request.coordinateSnapshot();
            waitingBackgroundJunctions = true;
            boolean accepted = submitWithSnapshotLease(
                "junctions",
                tok -> RoadNetworkGenerator.generateJunctionsPure(
                    junctionInput,
                    cfgCopy,
                    coords,
                    tok,
                    backgroundJunctionsProgress),
                this::onBackgroundJunctionsDelivered);
            if (!accepted) {
                waitingBackgroundJunctions = false;
                finishAsCancelled("junctions-submit-rejected", false);
            }
            return;
        }
        networkGenerator.tickPreviewSessionJunctions(session, RoadNetworkGenerator.PREVIEW_JUNCTIONS_PER_TICK, 8_000_000L);
        if (cancellationToken.isCancelled()) {
            finishAsCancelled("cancelled-in-junctions");
            return;
        }
        if (manager != null) {
            manager.updatePreviewJobProgress(this);
        }
        if (!session.hasMoreJunctions()) {
            phase = Phase.CONNECTIVITY;
        }
    }

    private void onBackgroundJunctionsDelivered(
            RoadPreviewAsyncExecutor.CompletedTask<RoadNetworkGenerator.PreparedJunctionsResult> done) {
        long deliverT0 = System.nanoTime();
        waitingBackgroundJunctions = false;
        lastBackgroundJunctionComputeNanos = done.computeNanos();
        diagnostics.recordBackgroundTask(done.queueNanos(), done.computeNanos());
        if (cancelled || cancellationToken.isCancelled() || phase != Phase.JUNCTIONS) {
            releaseCaptureResources("stale-junctions-delivery", false);
            releaseSessionIfOwnedByMainThread();
            return;
        }
        // B42-07: 交付前完整校验请求身份、地形世代、世界/维度、投影/项目版本与取消状态
        if (request != null && manager != null && !manager.isPreviewRequestStillValid(request)) {
            finishAsCancelled("stale-junctions-delivery", true);
            return;
        }
        if (RoadCorridorTerrainPrefetch.worldTerrainEpoch() != startWorldTerrainEpoch
                || (!startWorldKey.isEmpty() && manager != null && !startWorldKey.equals(manager.currentWorldKey()))) {
            finishAsCancelled("terrain-or-world-changed-junctions-delivery", true);
            return;
        }
        if (!done.isSuccess() || done.result() == null) {
            if (done.cancelled()) {
                finishAsCancelled("junctions-cancelled", false);
            } else {
                // B42-07 / B42-09: 包括 IncompleteTerrainSnapshotException 在内一律 fail-closed，绝不发布残缺预览
                finishAsFailed("junctions-failed", done.failure());
            }
            return;
        }
        networkGenerator.applyPreparedJunctionsToSession(session, done.result());
        phase = Phase.CONNECTIVITY;
        long deliveryElapsed = System.nanoTime() - deliverT0;
        lastBackgroundJunctionDeliveryNanos = deliveryElapsed;
        diagnostics.recordMainThreadDelivery(deliveryElapsed);
        if (manager != null) {
            manager.updatePreviewJobProgress(this);
        }
    }

    private void tickConnectivity() {
        // Phase 2.6.4.2B.4.3 (BJG04 / BJG05 / B43-03 / B43-07):
        // 将全网两阶段 Tunnel Shell → Tunnel Connectivity 迁移至单后台 Worker 线程，
        // 明确移交可变生成上下文唯一所有权（零大型体素深拷贝），交付前执行完整有效性门禁后进入 AGGREGATING。
        if (usingSnapshotPipeline && request != null && request.isBackgroundEligible() && manager != null) {
            if (waitingBackgroundConnectivity) {
                return;
            }
            if (session == null || !session.isValid()) {
                finishAsFailed("invalid-session-before-connectivity", null);
                return;
            }
            if (session.isTunnelConnectivityApplied() || !session.hasJunctionNodes()) {
                if (!session.isTunnelConnectivityApplied()) {
                    networkGenerator.applyPreparedConnectivityToSession(
                        session, RoadNetworkGenerator.PreparedConnectivityResult.empty());
                }
                phase = Phase.AGGREGATING;
                if (manager != null) {
                    manager.updatePreviewJobProgress(this);
                }
                return;
            }
            backgroundConnectivityProgress.set(0);
            long inputT0 = System.nanoTime();
            RoadNetworkGenerator.BackgroundConnectivityInput connectivityInput =
                RoadNetworkGenerator.captureBackgroundConnectivityInput(session);
            lastBackgroundConnectivityInputNanos = System.nanoTime() - inputT0;
            var cfgCopy = request.configSnapshotCopy();
            var coords = request.coordinateSnapshot();
            waitingBackgroundConnectivity = true;
            boolean accepted = submitWithSnapshotLease(
                "connectivity",
                tok -> RoadNetworkGenerator.generateConnectivityPure(
                    connectivityInput,
                    cfgCopy,
                    coords,
                    tok,
                    backgroundConnectivityProgress),
                this::onBackgroundConnectivityDelivered);
            if (!accepted) {
                waitingBackgroundConnectivity = false;
                finishAsCancelled("connectivity-submit-rejected", false);
            }
            return;
        }
        boolean done = networkGenerator.tickPreviewSessionTunnelConnectivity(
            session, CONNECTIVITY_BUDGET_NANOS);
        if (cancellationToken.isCancelled()) {
            finishAsCancelled("cancelled-in-connectivity");
            return;
        }
        if (manager != null) {
            manager.updatePreviewJobProgress(this);
        }
        if (done) {
            phase = Phase.AGGREGATING;
        }
    }

    private void onBackgroundConnectivityDelivered(
            RoadPreviewAsyncExecutor.CompletedTask<RoadNetworkGenerator.PreparedConnectivityResult> done) {
        long deliverT0 = System.nanoTime();
        waitingBackgroundConnectivity = false;
        diagnostics.recordBackgroundTask(done.queueNanos(), done.computeNanos());
        if (cancelled || cancellationToken.isCancelled() || phase != Phase.CONNECTIVITY) {
            releaseCaptureResources("stale-connectivity-delivery", false);
            releaseSessionIfOwnedByMainThread();
            return;
        }
        if (request != null && manager != null && !manager.isPreviewRequestStillValid(request)) {
            finishAsCancelled("stale-connectivity-delivery", true);
            return;
        }
        if (RoadCorridorTerrainPrefetch.worldTerrainEpoch() != startWorldTerrainEpoch
                || (!startWorldKey.isEmpty() && manager != null && !startWorldKey.equals(manager.currentWorldKey()))) {
            finishAsCancelled("terrain-or-world-changed-connectivity-delivery", true);
            return;
        }
        if (!done.isSuccess() || done.result() == null) {
            if (done.cancelled()) {
                finishAsCancelled("connectivity-cancelled", false);
            } else {
                finishAsFailed("connectivity-failed", done.failure());
            }
            return;
        }
        RoadNetworkGenerator.PreparedConnectivityResult res = done.result();
        lastBackgroundShellNanos = res.shellNanos();
        lastBackgroundConnectivityNanos = res.connectivityNanos();
        networkGenerator.applyPreparedConnectivityToSession(session, res);
        phase = Phase.AGGREGATING;
        long deliveryElapsed = System.nanoTime() - deliverT0;
        lastBackgroundConnectivityDeliveryNanos = deliveryElapsed;
        diagnostics.recordMainThreadDelivery(deliveryElapsed);
        if (manager != null) {
            manager.updatePreviewJobProgress(this);
        }
    }

    /**
     * BJG02: 统一原子快照租约申请与执行器所有权移交辅助方法。
     * 若申请租约后、提交执行器前发生任何异常或被执行器拒绝，{@code finally} 必然归还租约，杜绝租约泄漏。
     */
    private <T> boolean submitWithSnapshotLease(
            String consumerTag,
            java.util.function.Function<RoadPreviewCancellationToken, T> work,
            java.util.function.Consumer<RoadPreviewAsyncExecutor.CompletedTask<T>> delivery) {
        RoadTerrainCaptureCoordinator.SnapshotConsumerLease lease = captureCoordinator != null
            ? captureCoordinator.acquireSnapshotConsumerLease(consumerTag)
            : null;
        if (captureCoordinator != null && lease == null) {
            return false;
        }
        boolean handedOff = false;
        try {
            Runnable cleanup = lease != null ? lease::release : null;
            handedOff = manager.previewAsyncExecutor().submitLatest(
                request.requestSeq(),
                cancellationToken,
                work,
                delivery,
                cleanup);
            return handedOff;
        } finally {
            if (!handedOff && lease != null) {
                lease.release();
            }
        }
    }

    private void tickAggregate() {
        if (waitingBackgroundAggregation) {
            return;
        }
        // Phase 2.6.4.2A (B + E): 后台安全执行纵断面图表装配 + 经世界快照隔离的全网合并
        if (request != null && request.isBackgroundEligible() && manager != null
                && (session.aggregationStep() == RoadNetworkPreviewSession.AggregationStep.PENDING
                    || session.aggregationStep() == RoadNetworkPreviewSession.AggregationStep.PROFILES)) {
            long snapT0 = System.nanoTime();
            CapturedWorldBlockSnapshot worldSnapshot =
                networkGenerator.captureWorldSnapshotForAggregation(session);
            // BJG01: 将聚合阶段额外捕获的真实世界方块依赖区块并入在途保护集
            RoadCorridorTerrainPrefetch.expandInflightPreviewConstructionChunks(
                captureDimensionId, worldSnapshot.capturedChunkKeys());
            diagnostics.recordWorldSnapshotCapture(
                System.nanoTime() - snapT0,
                worldSnapshot.capturedBlockIdCount(),
                worldSnapshot.capturedSetBlockArgCount(),
                worldSnapshot.totalRawQueryCount());
            waitingBackgroundAggregation = true;
            boolean accepted = submitWithSnapshotLease(
                "aggregation",
                tok -> networkGenerator.computeProfilesAndMergePure(session, worldSnapshot, tok),
                this::onBackgroundAggregationDelivered);
            if (!accepted) {
                waitingBackgroundAggregation = false;
                finishAsCancelled("aggregation-submit-rejected");
            }
            return;
        }

        boolean done = networkGenerator.tickPreviewSessionAggregation(session);
        if (cancellationToken.isCancelled()) {
            finishAsCancelled("cancelled-in-aggregate");
            return;
        }
        if (manager != null) {
            manager.updatePreviewJobProgress(this);
        }
        if (!done) {
            return;
        }
        RoadNetworkGenerator.PreviewResult previewResult = session.completedPreview();
        if (previewResult == null) {
            finishAsFailed("missing-preview-result", null);
            return;
        }
        // TSC02: 汇总与校验完成后不再需要快照采样器，立刻释放地形快照内存预算与大对象引用
        if (captureCoordinator != null) {
            captureCoordinator.releaseCompletedSession();
        }
        // Phase 2.6.4.2A (A): 若需 Ghost 上传且具备后台资格，先在后台执行纯批次数据转换
        if (autoProjectGhosts && request != null && request.isBackgroundEligible() && manager != null) {
            if (!manager.completePreviewJobDeferringGhostPrep(this, previewResult)) {
                return;
            }
            waitingBackgroundGhostPrep = true;
            phase = Phase.PROJECTING;
            ghostTotal = Math.max(1, previewResult.aggregate().placementRecords.size());
            ghostProcessed = 0;
            boolean accepted = manager.previewAsyncExecutor().submitLatest(
                request.requestSeq(),
                cancellationToken,
                tok -> RoadPreviewAsyncExecutor.buildGhostUploadBatchesPure(previewResult.aggregate(), 512, tok),
                this::onBackgroundGhostBatchesDelivered);
            if (!accepted) {
                waitingBackgroundGhostPrep = false;
                finishAsCancelled("ghost-prep-submit-rejected");
            }
            return;
        }

        if (manager != null) {
            manager.completePreviewJob(this, previewResult, autoProjectGhosts);
        }
        if (phase == Phase.FAILED || phase == Phase.CANCELLED) {
            return;
        }
        if (autoProjectGhosts && manager != null && manager.hasPendingGhostProjection()) {
            ghostTotal = Math.max(1, manager.ghostProjectionTotal());
            ghostProcessed = manager.ghostProjectionProcessed();
            phase = Phase.PROJECTING;
            manager.updatePreviewJobProgress(this);
        } else {
            phase = Phase.COMPLETED;
        }
    }

    private void onBackgroundAggregationDelivered(
            RoadPreviewAsyncExecutor.CompletedTask<RoadNetworkGenerator.PreparedAggregationResult> done) {
        long deliverT0 = System.nanoTime();
        waitingBackgroundAggregation = false;
        diagnostics.recordBackgroundTask(done.queueNanos(), done.computeNanos());
        if (cancelled || cancellationToken.isCancelled() || phase != Phase.AGGREGATING) {
            releaseSessionIfOwnedByMainThread();
            return;
        }
        if (request != null && manager != null && !manager.isPreviewRequestStillValid(request)) {
            finishAsCancelled("stale-aggregation-delivery");
            return;
        }
        if (!done.isSuccess() || done.result() == null) {
            if (done.cancelled()) {
                finishAsCancelled("aggregation-cancelled", false);
            } else {
                // BEP04: 后台聚合异常走统一终止入口，确保快照与 Session 必然清理
                finishAsFailed("aggregation-failed", done.failure());
            }
            return;
        }
        RoadNetworkGenerator.PreparedAggregationResult aggResult = done.result();
        this.validatedInBackground = aggResult.validationCompleted();
        this.lastBackgroundValidationNanos = aggResult.validateTotalNanos();
        this.lastBackgroundOverburdenStripNanos = aggResult.overburdenStripNanos();
        this.lastBackgroundIndexBuildNanos = aggResult.indexBuildNanos();
        this.lastBackgroundJunctionValidateNanos = aggResult.junctionValidateNanos();
        this.lastBackgroundAcceptanceNanos = aggResult.acceptanceNanos();
        networkGenerator.applyPreparedAggregationToSession(session, aggResult);
        diagnostics.recordMainThreadDelivery(System.nanoTime() - deliverT0);
        if (manager != null) {
            manager.updatePreviewJobProgress(this);
        }
    }

    private void onBackgroundGhostBatchesDelivered(
            RoadPreviewAsyncExecutor.CompletedTask<List<Map<BlockPos, String>>> done) {
        long deliverT0 = System.nanoTime();
        waitingBackgroundGhostPrep = false;
        diagnostics.recordBackgroundTask(done.queueNanos(), done.computeNanos());
        if (cancelled || cancellationToken.isCancelled() || phase != Phase.PROJECTING) {
            return;
        }
        if (request != null && manager != null && !manager.isPreviewRequestStillValid(request)) {
            finishAsCancelled("stale-ghost-prep-delivery");
            return;
        }
        if (!done.isSuccess() || done.result() == null) {
            if (done.cancelled()) {
                finishAsCancelled("ghost-prep-cancelled", false);
            } else {
                // BEP04: 统一终止入口
                finishAsFailed("ghost-prep-failed", done.failure());
            }
            return;
        }
        List<Map<BlockPos, String>> batches = done.result();
        int totalBlocks = 0;
        for (Map<BlockPos, String> b : batches) {
            totalBlocks += b.size();
        }
        diagnostics.recordGhostBeginConvert(done.computeNanos(), totalBlocks);
        diagnostics.recordMainThreadDelivery(System.nanoTime() - deliverT0);
        if (manager != null) {
            manager.beginPrebuiltGhostProjection(batches, totalBlocks);
            if (!manager.hasPendingGhostProjection()) {
                phase = Phase.COMPLETED;
                manager.finishPreviewJobProjection(this);
            } else {
                ghostTotal = Math.max(1, manager.ghostProjectionTotal());
                ghostProcessed = manager.ghostProjectionProcessed();
                manager.updatePreviewJobProgress(this);
            }
        }
    }

    private void tickProjecting() {
        if (waitingBackgroundGhostPrep) {
            return;
        }
        boolean stillUploading = manager != null && manager.tickGhostProjection();
        if (manager != null) {
            ghostProcessed = manager.ghostProjectionProcessed();
            ghostTotal = Math.max(ghostTotal, manager.ghostProjectionTotal());
            manager.updatePreviewJobProgress(this);
        }
        if (!stillUploading) {
            phase = Phase.COMPLETED;
            if (manager != null) {
                manager.finishPreviewJobProjection(this);
            }
        }
    }

    private boolean isTerminalPhase() {
        return phase == Phase.COMPLETED || phase == Phase.CANCELLED || phase == Phase.FAILED;
    }

    private void finishAsCancelled(String reason) {
        finishAsCancelled(reason, false);
    }

    /** BEP04: 统一幂等取消/失效终止入口。 */
    private void finishAsCancelled(String reason, boolean invalidated) {
        if (isTerminalPhase()) {
            return;
        }
        cancelled = true;
        String effectiveReason = reason != null ? reason : "cancelled";
        cancellationToken.cancel(effectiveReason);
        long cancelledAt = cancellationToken.cancelledAtNanos();
        if (cancelledAt > 0L) {
            diagnostics.recordCancelLatency(Math.max(0L, System.nanoTime() - cancelledAt));
        }
        releaseCaptureResources(effectiveReason, invalidated);
        releaseSessionIfOwnedByMainThread();
        phase = Phase.CANCELLED;
        if (manager != null) {
            if (invalidated) {
                manager.invalidateStaleInflightPreviewJob(this);
            } else {
                manager.finishCancelledPreviewJob(this);
            }
        }
    }

    /** BEP04: 统一幂等失败终止入口，覆盖全部后台与主线程异常路径并保留失败原因与轻量诊断。 */
    private void finishAsFailed(String reason, Throwable cause) {
        if (isTerminalPhase()) {
            return;
        }
        String effectiveReason = reason != null ? reason : "failed";
        terminalFailureReason = effectiveReason;
        cancellationToken.cancel("failed:" + effectiveReason);
        releaseCaptureResources(effectiveReason, false);
        releaseSessionIfOwnedByMainThread();
        phase = Phase.FAILED;
        if (manager != null) {
            if (cause != null) {
                manager.failPreviewJob(this, cause);
            } else {
                manager.failPreviewJob(this);
            }
            manager.recordFinalPreviewDiagnostics(this);
        }
    }

    /** TSC02: 取消/失效/失败时立刻释放地形采集 Job、采样器、标高中间结果与内存预算。 */
    private void releaseCaptureResources(String reason, boolean invalidated) {
        if (captureCoordinator != null) {
            if (invalidated) {
                captureCoordinator.invalidateCurrent(reason);
            } else {
                captureCoordinator.cancelCurrent(reason);
            }
        }
        preparedTopology = null;
        preparedElevation = null;
        cachedLiveCaptureSampler = null;
        cachedLiveVoxelReader = null;
    }

    /** APB04 / B41-04 / B42-03 / B43-06: 仅在后台工作线程未占用 Session 时由主线程释放中间数据，避免跨线程并发修改 Session。 */
    private void releaseSessionIfOwnedByMainThread() {
        if (session != null
                && !waitingBackgroundAggregation
                && !waitingBackgroundEdges
                && !waitingBackgroundJunctions
                && !waitingBackgroundConnectivity) {
            session.releaseIntermediateResults();
        }
    }

    /** APB04: cancel() 仅设置协作式取消信号，绝不直接跨线程清理正在后台运行中的 Session 可变状态。 */
    public void cancel() {
        cancelled = true;
        cancellationToken.cancel("user-cancelled");
    }

    /** TSC02 / BEP04: 主线程显式取消入口——幂等设置 CANCELLED 并释放主线程持有资源。 */
    void cancelAndReleaseOnMainThread(String reason) {
        if (isTerminalPhase()) {
            return;
        }
        cancelled = true;
        String effectiveReason = reason != null ? reason : "user-cancelled";
        cancellationToken.cancel(effectiveReason);
        long cancelledAt = cancellationToken.cancelledAtNanos();
        if (cancelledAt > 0L) {
            diagnostics.recordCancelLatency(Math.max(0L, System.nanoTime() - cancelledAt));
        }
        releaseCaptureResources(effectiveReason, false);
        releaseSessionIfOwnedByMainThread();
        phase = Phase.CANCELLED;
    }

    public boolean isRunning() {
        return !cancelled
            && phase != Phase.COMPLETED
            && phase != Phase.CANCELLED
            && phase != Phase.FAILED;
    }

    public Phase phase() {
        return phase;
    }

    public int processedWorkUnits() {
        if (session == null) {
            return 0;
        }
        int processed = 0;
        if (phase.ordinal() > Phase.PREPARING.ordinal()) {
            processed += PREPARE_WORK_UNITS;
        }
        if (waitingBackgroundEdges) {
            processed += backgroundEdgesProgress.get();
        } else if (waitingBackgroundJunctions) {
            processed += session.processedWorkUnits() + backgroundJunctionsProgress.get();
        } else {
            processed += session.processedWorkUnits();
        }
        if (phase == Phase.CONNECTIVITY) {
            processed += waitingBackgroundConnectivity
                ? backgroundConnectivityProgress.get()
                : session.processedTunnelConnectivityWorkUnits();
        } else if (phase.ordinal() > Phase.CONNECTIVITY.ordinal()) {
            processed += session.tunnelConnectivityWorkUnits();
        }
        if (phase == Phase.AGGREGATING
            || phase == Phase.PROJECTING
            || phase == Phase.COMPLETED) {
            processed += session.processedAggregationWorkUnits();
        }
        if (phase == Phase.PROJECTING || phase == Phase.COMPLETED) {
            processed += Math.min(ghostTotal, Math.max(0, ghostProcessed));
        }
        return Math.min(totalWorkUnits(), processed);
    }

    public int totalWorkUnits() {
        int base = session != null ? session.totalWorkUnits() : 0;
        int connectivity = session != null ? session.tunnelConnectivityWorkUnits() : 1;
        int total = PREPARE_WORK_UNITS + base + connectivity;
        if (session != null) {
            total += session.aggregationWorkUnits();
        } else {
            total += 3;
        }
        if (phase == Phase.PROJECTING || phase == Phase.COMPLETED) {
            total += Math.max(0, ghostTotal);
        } else if (autoProjectGhosts) {
            total += 1;
        }
        return Math.max(1, total);
    }

    public float progressFraction() {
        return PluginJobProgressUi.fraction(processedWorkUnits(), totalWorkUnits());
    }

    public int progressPercent() {
        return PluginJobProgressUi.percent(processedWorkUnits(), totalWorkUnits());
    }

    public String phaseTranslationKey() {
        return phaseTranslationKey(phase);
    }

    public static String phaseTranslationKey(Phase phase) {
        return switch (phase) {
            case PENDING -> "plugin.road.preview_phase_pending";
            case PREPARING -> "plugin.road.preview_phase_preparing";
            case EDGES -> "plugin.road.preview_phase_edges";
            case CONNECTIVITY -> "plugin.road.preview_phase_connectivity";
            case JUNCTIONS -> "plugin.road.preview_phase_junctions";
            case AGGREGATING -> "plugin.road.preview_phase_aggregating";
            case PROJECTING -> "plugin.road.preview_phase_projecting";
            default -> "plugin.road.preview_phase_edges";
        };
    }

    boolean autoProjectGhosts() {
        return autoProjectGhosts;
    }

    RoadNetwork sourceNetwork() {
        return sourceNetwork;
    }

    void markFailed() {
        phase = Phase.FAILED;
    }

    void markCancelled() {
        phase = Phase.CANCELLED;
    }
}
