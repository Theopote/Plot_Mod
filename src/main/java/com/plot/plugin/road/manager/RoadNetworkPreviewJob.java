package com.plot.plugin.road.manager;

import com.plot.infrastructure.event.block.BlockProjectionHandler;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.RoadNetworkPreviewSession;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.async.RoadPreviewFrameDiagnostics;
import com.plot.plugin.road.async.RoadPreviewRequest;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch;
import com.plot.plugin.ui.PluginJobProgressUi;
import net.minecraft.world.World;

/**
 * 路网预览分帧 job：每帧在主线程推进若干边/路口生成，避免 UI 长时间阻塞。
 * <p>
 * World 采样必须在主线程，故不使用后台线程；由 {@link RoadUIManager} 每帧 {@link #tick()}。
 * <p>
 * 进度覆盖准备、边/路口、隧道连通、汇总子步进与幽灵投影，避免「条已满仍卡住」。
 */
public final class RoadNetworkPreviewJob {

    /** 准备阶段计入进度的虚拟工作量。 */
    static final int PREPARE_WORK_UNITS = 1;
    /** 壳层/连通每帧时间预算（纳秒）。 */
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

    /** TCA01: 任务启动时捕获的世界地形世代。 */
    public long startWorldTerrainEpoch() {
        return startWorldTerrainEpoch;
    }

    /** TCA03: 任务启动时捕获的世界会话键。 */
    public String startWorldKey() {
        return startWorldKey;
    }

    public void tick() {
        if (phase == Phase.COMPLETED || phase == Phase.CANCELLED || phase == Phase.FAILED) {
            return;
        }
        if (cancelled || cancellationToken.isCancelled()) {
            cancelled = true;
            cancellationToken.cancel("job-cancelled");
            if (session != null) {
                session.releaseIntermediateResults();
            }
            phase = Phase.CANCELLED;
            manager.finishCancelledPreviewJob(this);
            return;
        }
        // TCA01/TCA03/TCB04: 预览及 PROJECTING 幽灵上传期间若世界地形世代变更或世界切换，立即终止在途作业并清理陈旧幽灵
        if (RoadCorridorTerrainPrefetch.worldTerrainEpoch() != startWorldTerrainEpoch
                || (!startWorldKey.isEmpty() && !startWorldKey.equals(manager.currentWorldKey()))) {
            cancellationToken.cancel("terrain-or-world-changed");
            if (session != null) {
                session.releaseIntermediateResults();
            }
            phase = Phase.CANCELLED;
            manager.invalidateStaleInflightPreviewJob(this);
            return;
        }

        World world = RoadNetworkGenerator.getClientWorld();
        if (world == null || networkGenerator == null) {
            phase = Phase.FAILED;
            manager.failPreviewJob(this);
            return;
        }

        long tickStarted = System.nanoTime();
        try {
            switch (phase) {
                case PENDING -> beginSession(world);
                case PREPARING -> tickPrepare();
                case EDGES -> tickEdges();
                case JUNCTIONS -> tickJunctions();
                case CONNECTIVITY -> tickConnectivity();
                case AGGREGATING -> tickAggregate();
                case PROJECTING -> tickProjecting();
                default -> {
                }
            }
        } catch (Throwable t) {
            // 含 NoClassDefFoundError：增量编译/热替换时嵌套类短暂缺失不能每帧冒泡到 PlotScreen。
            cancellationToken.cancel("failed");
            if (session != null) {
                session.releaseIntermediateResults();
            }
            phase = Phase.FAILED;
            manager.failPreviewJob(this, t);
        } finally {
            diagnostics.recordTick(System.nanoTime() - tickStarted);
        }
    }

    private void beginSession(World world) {
        // APA03: 将保守施工区块依赖计算从点击按钮同步路径迁入 PENDING 帧，避免进度条出现前阻塞主线程
        RoadNetwork targetNet = request != null ? request.networkSnapshotCopy() : sourceNetwork;
        long fpT0 = System.nanoTime();
        RoadCorridorTerrainPrefetch.registerInflightPreviewConstructionChunks(
            manager != null ? manager.resolveDimensionIdForJob(world) : "",
            RoadCorridorTerrainPrefetch.computeConservativeNetworkChunkFootprint(
                targetNet, networkGenerator.coordinateTransformer(), networkGenerator.getConfig(), 1));
        long fpElapsed = System.nanoTime() - fpT0;
        long bsT0 = System.nanoTime();
        session = networkGenerator.beginPreviewSession(targetNet, world);
        diagnostics.recordBeginSession((System.nanoTime() - bsT0) + fpElapsed);
        if (!session.isValid()) {
            phase = Phase.FAILED;
            manager.failPreviewJob(this);
            return;
        }
        session.bindCancellationToken(cancellationToken);
        session.bindFrameDiagnostics(diagnostics);
        phase = Phase.PREPARING;
        manager.updatePreviewJobProgress(this);
    }

    private void tickPrepare() {
        networkGenerator.preparePreviewSession(session);
        phase = Phase.EDGES;
        manager.updatePreviewJobProgress(this);
    }

    private void tickEdges() {
        networkGenerator.tickPreviewSessionEdges(session, RoadNetworkGenerator.PREVIEW_EDGES_PER_TICK, 8_000_000L);
        manager.updatePreviewJobProgress(this);
        if (!session.hasMoreEdges()) {
            phase = Phase.JUNCTIONS;
        }
    }

    private void tickJunctions() {
        networkGenerator.tickPreviewSessionJunctions(session, RoadNetworkGenerator.PREVIEW_JUNCTIONS_PER_TICK, 8_000_000L);
        manager.updatePreviewJobProgress(this);
        if (!session.hasMoreJunctions()) {
            // 路口权威高程场就绪后再写壳与连通清障。
            phase = Phase.CONNECTIVITY;
        }
    }

    private void tickConnectivity() {
        boolean done = networkGenerator.tickPreviewSessionTunnelConnectivity(
            session, CONNECTIVITY_BUDGET_NANOS);
        manager.updatePreviewJobProgress(this);
        if (done) {
            phase = Phase.AGGREGATING;
        }
    }

    private void tickAggregate() {
        boolean done = networkGenerator.tickPreviewSessionAggregation(session);
        manager.updatePreviewJobProgress(this);
        if (!done) {
            return;
        }
        RoadNetworkGenerator.PreviewResult previewResult = session.completedPreview();
        if (previewResult == null) {
            phase = Phase.FAILED;
            manager.failPreviewJob(this);
            return;
        }
        manager.completePreviewJob(this, previewResult, autoProjectGhosts);
        if (phase == Phase.FAILED || phase == Phase.CANCELLED) {
            return;
        }
        if (autoProjectGhosts && manager.hasPendingGhostProjection()) {
            ghostTotal = Math.max(1, manager.ghostProjectionTotal());
            ghostProcessed = manager.ghostProjectionProcessed();
            phase = Phase.PROJECTING;
            manager.updatePreviewJobProgress(this);
        } else {
            phase = Phase.COMPLETED;
        }
    }

    private void tickProjecting() {
        boolean stillUploading = manager.tickGhostProjection();
        ghostProcessed = manager.ghostProjectionProcessed();
        ghostTotal = Math.max(ghostTotal, manager.ghostProjectionTotal());
        manager.updatePreviewJobProgress(this);
        if (!stillUploading) {
            phase = Phase.COMPLETED;
            manager.finishPreviewJobProjection(this);
        }
    }

    public void cancel() {
        cancelled = true;
        cancellationToken.cancel("user-cancelled");
        if (session != null) {
            session.releaseIntermediateResults();
        }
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
            // Reserve at least one unit so the bar cannot sit at 100% before projection.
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
