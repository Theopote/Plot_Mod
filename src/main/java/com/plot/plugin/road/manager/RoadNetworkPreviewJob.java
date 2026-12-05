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
    private boolean waitingBackgroundAggregation;
    private boolean waitingBackgroundGhostPrep;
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

    public void tick() {
        if (phase == Phase.COMPLETED || phase == Phase.CANCELLED || phase == Phase.FAILED) {
            return;
        }
        if (cancelled || cancellationToken.isCancelled()) {
            finishAsCancelled("job-cancelled");
            return;
        }
        // APB03 / TCA01 / TCA03: 统一请求有效性校验（地形世代、世界会话、项目、编辑/配置/投影版本）
        if (request != null && manager != null && !manager.isPreviewRequestStillValid(request)) {
            cancellationToken.cancel("request-invalidated");
            releaseCaptureResources("request-invalidated", true);
            releaseSessionIfOwnedByMainThread();
            phase = Phase.CANCELLED;
            manager.invalidateStaleInflightPreviewJob(this);
            return;
        }
        if (RoadCorridorTerrainPrefetch.worldTerrainEpoch() != startWorldTerrainEpoch
                || (!startWorldKey.isEmpty() && manager != null && !startWorldKey.equals(manager.currentWorldKey()))) {
            cancellationToken.cancel("terrain-or-world-changed");
            releaseCaptureResources("terrain-or-world-changed", true);
            releaseSessionIfOwnedByMainThread();
            phase = Phase.CANCELLED;
            if (manager != null) {
                manager.invalidateStaleInflightPreviewJob(this);
            }
            return;
        }

        World world = RoadNetworkGenerator.getClientWorld();
        boolean hasOfflineHooks = manager != null && manager.offlinePreviewTerrainHooks() != null;
        if ((world == null && !hasOfflineHooks) || networkGenerator == null) {
            releaseCaptureResources("world-unavailable", false);
            phase = Phase.FAILED;
            if (manager != null) {
                manager.failPreviewJob(this);
            }
            return;
        }

        long tickStarted = System.nanoTime();
        boolean terminalAfterTick = false;
        try {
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
            terminalAfterTick = (phase == Phase.COMPLETED || phase == Phase.CANCELLED || phase == Phase.FAILED);
        } catch (CancellationException ce) {
            // APB06: 明确区分协作取消与普通生成失败
            finishAsCancelled("cooperative-cancel");
            terminalAfterTick = true;
        } catch (Throwable t) {
            cancellationToken.cancel("failed");
            releaseCaptureResources("failed", false);
            releaseSessionIfOwnedByMainThread();
            phase = Phase.FAILED;
            if (manager != null) {
                manager.failPreviewJob(this, t);
            }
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
            phase = Phase.FAILED;
            if (manager != null) {
                manager.failPreviewJob(this);
            }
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
                phase = Phase.FAILED;
                if (manager != null) {
                    manager.failPreviewJob(this, done.failure());
                }
            }
            return;
        }
        World world = RoadNetworkGenerator.getClientWorld();
        boolean hasOfflineHooks = manager != null && manager.offlinePreviewTerrainHooks() != null;
        if (world == null && !hasOfflineHooks) {
            phase = Phase.FAILED;
            if (manager != null) {
                manager.failPreviewJob(this);
            }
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

        // Phase 2.6.4.2B.3 (B3-03 / TSC01 / TSC05):
        // 若当前世界地形上下文完整有效，接入两级分帧地形快照 + 后台纯内存全网标高求解子流程
        RoadTerrainSnapshotReadiness.ProductionContext initialCtx =
            manager != null ? manager.currentTerrainProductionContext(world) : null;
        if (request != null && manager != null && initialCtx != null && initialCtx.isCompleteAndValid()) {
            this.preparedTopology = topo;
            this.usingSnapshotPipeline = true;
            this.captureCoordinator = new RoadTerrainCaptureCoordinator(manager.previewAsyncExecutor());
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

        if (world == null) {
            phase = Phase.FAILED;
            if (manager != null) {
                manager.failPreviewJob(this);
            }
            return;
        }
        session = networkGenerator.beginPreviewSessionFromPreparedTopology(
            request != null ? request.networkSnapshotCopy() : sourceNetwork,
            topo,
            world,
            request != null ? request.incrementalCacheClearEpoch() : -1L);
        if (!session.isValid()) {
            phase = Phase.FAILED;
            if (manager != null) {
                manager.failPreviewJob(this);
            }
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
            phase = Phase.FAILED;
            if (manager != null) {
                manager.failPreviewJob(this);
            }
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
                    releaseCaptureResources("capture-adapters-unavailable", false);
                    phase = Phase.FAILED;
                    if (manager != null) {
                        manager.failPreviewJob(this);
                    }
                    return;
                }
                captureCoordinator.stepWorldCaptureOnly(cachedLiveCaptureSampler, cachedLiveVoxelReader);
            }
            case COLUMN_READY -> {
                if (preparedElevation == null) {
                    // TSC04: 消费一级采样器前再次校验实时上下文与门禁
                    SnapshotTerrainSampler l1Sampler = captureCoordinator.validatedColumnSamplerOrNull();
                    if (l1Sampler == null || preparedTopology == null) {
                        finishAsCancelled("l1-sampler-invalidated");
                        return;
                    }
                    waitingBackgroundElevation = true;
                    RoadNetwork topoNet = preparedTopology.generationNetwork();
                    var cfgCopy = request.configSnapshotCopy();
                    var coords = request.coordinateSnapshot();
                    boolean accepted = manager.previewAsyncExecutor().submitLatest(
                        request.requestSeq(),
                        cancellationToken,
                        tok -> RoadNetworkGenerator.prepareElevationPure(topoNet, cfgCopy, coords, l1Sampler, tok),
                        this::onBackgroundElevationDelivered);
                    if (!accepted) {
                        waitingBackgroundElevation = false;
                        finishAsCancelled("elevation-submit-rejected");
                    }
                }
            }
            case GENERATION_READY -> {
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
                    releaseCaptureResources("invalid-prepared-session", false);
                    phase = Phase.FAILED;
                    if (manager != null) {
                        manager.failPreviewJob(this);
                    }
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
            case CANCELLED, INVALIDATED -> finishAsCancelled("terrain-capture-" + stage.name().toLowerCase());
            case UNLOADED_CHUNK, BUDGET_EXCEEDED, FAILED -> {
                releaseCaptureResources("terrain-capture-" + stage.name().toLowerCase(), false);
                phase = Phase.FAILED;
                if (manager != null) {
                    manager.failPreviewJob(this);
                }
            }
            case IDLE -> {
                releaseCaptureResources("terrain-capture-idle", false);
                phase = Phase.FAILED;
                if (manager != null) {
                    manager.failPreviewJob(this);
                }
            }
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
                finishAsCancelled("elevation-cancelled");
            } else {
                releaseCaptureResources("elevation-failed", false);
                phase = Phase.FAILED;
                if (manager != null) {
                    manager.failPreviewJob(this, done.failure());
                }
            }
            return;
        }
        this.preparedElevation = done.result();
        // 触发二级体素规划（复用后台已解出的全网节点标高）
        boolean volumeStarted = captureCoordinator.beginVolumeStage(preparedElevation.nodeElevations());
        diagnostics.recordMainThreadDelivery(System.nanoTime() - deliverT0);
        if (!volumeStarted) {
            RoadTerrainCaptureCoordinator.Stage s = captureCoordinator.stage();
            if (s == RoadTerrainCaptureCoordinator.Stage.CANCELLED
                    || s == RoadTerrainCaptureCoordinator.Stage.INVALIDATED) {
                finishAsCancelled("volume-start-" + s.name().toLowerCase());
            } else {
                releaseCaptureResources("volume-start-rejected", false);
                phase = Phase.FAILED;
                if (manager != null) {
                    manager.failPreviewJob(this);
                }
            }
            return;
        }
        if (manager != null) {
            manager.updatePreviewJobProgress(this);
        }
    }

    private void tickEdges() {
        networkGenerator.tickPreviewSessionEdges(session, RoadNetworkGenerator.PREVIEW_EDGES_PER_TICK, 8_000_000L);
        if (cancellationToken.isCancelled()) {
            finishAsCancelled("cancelled-in-edges");
            return;
        }
        if (manager != null) {
            manager.updatePreviewJobProgress(this);
        }
        if (!session.hasMoreEdges()) {
            phase = Phase.JUNCTIONS;
        }
    }

    private void tickJunctions() {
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

    private void tickConnectivity() {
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
            diagnostics.recordWorldSnapshotCapture(
                System.nanoTime() - snapT0,
                worldSnapshot.capturedBlockIdCount(),
                worldSnapshot.capturedSetBlockArgCount(),
                worldSnapshot.totalRawQueryCount());
            waitingBackgroundAggregation = true;
            boolean accepted = manager.previewAsyncExecutor().submitLatest(
                request.requestSeq(),
                cancellationToken,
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
            releaseCaptureResources("missing-preview-result", false);
            phase = Phase.FAILED;
            if (manager != null) {
                manager.failPreviewJob(this);
            }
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
                finishAsCancelled("aggregation-cancelled");
            } else {
                phase = Phase.FAILED;
                if (manager != null) {
                    manager.failPreviewJob(this, done.failure());
                }
            }
            return;
        }
        networkGenerator.applyPreparedAggregationToSession(session, done.result());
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
                finishAsCancelled("ghost-prep-cancelled");
            } else {
                phase = Phase.FAILED;
                if (manager != null) {
                    manager.failPreviewJob(this, done.failure());
                }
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

    private void finishAsCancelled(String reason) {
        cancelled = true;
        cancellationToken.cancel(reason);
        long cancelledAt = cancellationToken.cancelledAtNanos();
        if (cancelledAt > 0L) {
            diagnostics.recordCancelLatency(Math.max(0L, System.nanoTime() - cancelledAt));
        }
        releaseCaptureResources(reason, false);
        releaseSessionIfOwnedByMainThread();
        phase = Phase.CANCELLED;
        if (manager != null) {
            manager.finishCancelledPreviewJob(this);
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

    /** APB04: 仅在后台工作线程未占用 Session 时由主线程释放中间数据，避免跨线程并发修改 Session。 */
    private void releaseSessionIfOwnedByMainThread() {
        if (session != null && !waitingBackgroundAggregation) {
            session.releaseIntermediateResults();
        }
    }

    /** APB04: cancel() 仅设置协作式取消信号，绝不直接跨线程清理正在后台运行中的 Session 可变状态。 */
    public void cancel() {
        cancelled = true;
        cancellationToken.cancel("user-cancelled");
    }

    /** TSC02: 主线程显式取消入口——立即设置 CANCELLED 状态并彻底释放地形采集 Job/Sampler/预算与主线程会话资源。 */
    void cancelAndReleaseOnMainThread(String reason) {
        cancelled = true;
        cancellationToken.cancel(reason != null ? reason : "user-cancelled");
        long cancelledAt = cancellationToken.cancelledAtNanos();
        if (cancelledAt > 0L) {
            diagnostics.recordCancelLatency(Math.max(0L, System.nanoTime() - cancelledAt));
        }
        releaseCaptureResources(reason != null ? reason : "user-cancelled", false);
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
        processed += session.processedWorkUnits();
        if (phase == Phase.CONNECTIVITY) {
            processed += session.processedTunnelConnectivityWorkUnits();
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
