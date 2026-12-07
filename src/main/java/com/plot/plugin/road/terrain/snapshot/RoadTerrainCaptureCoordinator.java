package com.plot.plugin.road.terrain.snapshot;

import com.plot.api.world.ICoordinateService;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
import com.plot.plugin.road.RoadNetworkGenerator;
import com.plot.plugin.road.async.RoadPreviewAsyncExecutor;
import com.plot.plugin.road.async.RoadPreviewCancellationToken;
import com.plot.plugin.road.async.RoadPreviewRequest;
import com.plot.plugin.road.model.RoadNetwork;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCapturePlan.ColumnCapturePlan;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainCapturePlan.VolumeCapturePlan;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.CaptureOutcome;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainMemoryBudget.RequestBudgetSession;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotDiagnostics.VoxelFlagsReader;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness.Evaluation;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness.ProductionContext;
import com.plot.plugin.road.terrain.snapshot.RoadTerrainSnapshotReadiness.ReadinessStatus;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Phase 2.6.4.2B.2 (B2-02 / B2-03 / B2-04 / B2-05 / B2-06 / B2-07 / B2-08):
 * 两级地形快照异步规划、世界线程分帧采集、动态失效与生命周期协调器。
 * <p>
 * 复用现有 {@link RoadPreviewAsyncExecutor} 单后台 Worker 线程与最新请求优先机制：
 * <ul>
 *   <li>后台线程仅执行纯几何规划（{@code planColumnsWithBudget} / {@code planVolumesWithBudget}）
 *       与冻结后的确定性 SHA-256 指纹计算，绝不持有或读取实时 {@code World}；</li>
 *   <li>世界所属线程仅执行受时间预算（默认 3 ms）与最大工作单元数约束的分帧采集
 *       （{@link RoadColumnTerrainCaptureJob} / {@link RoadVolumeTerrainCaptureJob}），
 *       绝不通过 {@code Future.get}/{@code join} 阻塞；</li>
 *   <li>采集前、每次分帧推进、冻结前、后台交付与最终门禁均校验实时 {@link ProductionContext}，
 *       任意地形变化/世界维度切换/投影漂移/取消/超预算均立即终止并释放内存。</li>
 * </ul>
 */
public final class RoadTerrainCaptureCoordinator {

    public enum Stage {
        IDLE,
        PENDING,
        COLUMN_PLANNING,
        COLUMN_CAPTURING,
        COLUMN_VALIDATING,
        COLUMN_READY,
        VOLUME_PLANNING,
        VOLUME_CAPTURING,
        VOLUME_VALIDATING,
        GENERATION_READY,
        CANCELLED,
        INVALIDATED,
        UNLOADED_CHUNK,
        BUDGET_EXCEEDED,
        FAILED
    }

    /** B2-01 / B2-02: 单次世界线程分帧采集预算参数（纯内部参数，不暴露给普通用户 UI）。 */
    public record StepBudgetConfig(
            long columnTimeBudgetNanos,
            int columnMaxUnitsPerStep,
            long volumeTimeBudgetNanos,
            int volumeMaxVoxelsPerStep) {

        public static final StepBudgetConfig DEFAULT = new StepBudgetConfig(
            RoadColumnTerrainCaptureJob.DEFAULT_STEP_TIME_BUDGET_NANOS,
            RoadColumnTerrainCaptureJob.DEFAULT_MAX_WORK_UNITS_PER_STEP,
            RoadVolumeTerrainCaptureJob.DEFAULT_STEP_TIME_BUDGET_NANOS,
            RoadVolumeTerrainCaptureJob.DEFAULT_MAX_VOXELS_PER_STEP);
    }

    /** TSC02: 终止或完成后保留的独立轻量诊断摘要（绝不持有 Job/Sampler/Reader/Snapshot/数组引用）。 */
    public record CaptureDiagnosticsSnapshot(
            long requestSeq,
            Stage finalStage,
            long l1PlanNanos,
            long l2PlanNanos,
            RoadColumnTerrainCaptureJob.StepStats l1StepStats,
            RoadVolumeTerrainCaptureJob.StepStats l2StepStats,
            long peakEstimatedBytes) {
    }

    /**
     * BGE01: 快照消费者资源租约。
     * <p>
     * 凡消费 L1/L2 快照采样器的后台任务（标高求解、Edges、Junctions、聚合等）必须在提交前申请租约，
     * 并在任务真正退出（包括待办被替换/取消/丢弃或 Worker 执行结束）时通过幂等 {@link #release()} 归还。
     * 只要仍有未归还租约，对应快照内存预算绝不提前归零。
     */
    public static final class SnapshotConsumerLease {
        private final RoadTerrainCaptureCoordinator owner;
        private final ActiveCapture capture;
        private final String consumerTag;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private SnapshotConsumerLease(
                RoadTerrainCaptureCoordinator owner,
                ActiveCapture capture,
                String consumerTag) {
            this.owner = owner;
            this.capture = capture;
            this.consumerTag = consumerTag != null ? consumerTag : "consumer";
        }

        public String consumerTag() {
            return consumerTag;
        }

        public boolean isReleased() {
            return released.get();
        }

        /** 幂等归还租约；多次调用安全。 */
        public void release() {
            if (released.compareAndSet(false, true) && owner != null && capture != null) {
                owner.onWorkerTaskExited(capture);
            }
        }
    }

    /**
     * BGE01 / BJG03: 跨请求地形快照内存重叠诊断与快照预算追踪器（由 {@code RoadPreviewManager} 持有）。
     * <p>
     * 明确边界：本追踪器仅统计 L1/L2 地形快照与采集规划估算字节数，不代表完整 JVM Heap
     * （道路边体素、路口原语、Connectivity、聚合结果与 Ghost 批次内存另行在轻量诊断与 Phase 2.6.4.3 实测）。
     */
    public static final class CrossRequestBudgetTracker {
        private final long hardOverlapLimitBytes;
        private final ConcurrentLinkedDeque<RoadTerrainCaptureCoordinator> coordinators = new ConcurrentLinkedDeque<>();
        private final AtomicLong peakOverlapBytes = new AtomicLong(0L);
        private final Object reservationLock = new Object();

        public CrossRequestBudgetTracker() {
            this(RoadTerrainMemoryBudget.DEFAULT.hardBudgetBytes() * 2L);
        }

        public CrossRequestBudgetTracker(long hardOverlapLimitBytes) {
            this.hardOverlapLimitBytes = Math.max(1L, hardOverlapLimitBytes);
        }

        public void register(RoadTerrainCaptureCoordinator coordinator) {
            if (coordinator == null) {
                return;
            }
            pruneReleased();
            if (!coordinators.contains(coordinator)) {
                coordinators.add(coordinator);
            }
            sampleOverlap();
        }

        public void pruneReleased() {
            coordinators.removeIf(c -> c == null || (c.active == null && c.isBudgetReleased()));
        }

        public long totalLiveBytes() {
            long total = 0L;
            for (RoadTerrainCaptureCoordinator c : coordinators) {
                if (c != null) {
                    total += c.currentLiveBudgetBytes();
                }
            }
            peakOverlapBytes.accumulateAndGet(total, Math::max);
            return total;
        }

        public void sampleOverlap() {
            totalLiveBytes();
        }

        public long peakOverlapBytes() {
            return peakOverlapBytes.get();
        }

        public int activeCoordinatorCount() {
            pruneReleased();
            int count = 0;
            for (RoadTerrainCaptureCoordinator c : coordinators) {
                if (c != null && !c.isBudgetReleased()) {
                    count++;
                }
            }
            return count;
        }

        public long hardOverlapLimitBytes() {
            return hardOverlapLimitBytes;
        }

        public boolean isWithinOverlapBudget() {
            return totalLiveBytes() < hardOverlapLimitBytes;
        }

        /** BJG03: 原子检查现有跨请求快照存活占用 + 本次预分配增量是否仍在快照重叠上限内。 */
        public boolean canAccommodateSnapshotAllocation(long additionalBytes) {
            synchronized (reservationLock) {
                long current = totalLiveBytes();
                return current + Math.max(0L, additionalBytes) <= hardOverlapLimitBytes;
            }
        }
    }

    private final RoadPreviewAsyncExecutor executor;
    private final RoadTerrainMemoryBudget memoryBudget;
    private final StepBudgetConfig stepBudget;
    private final LongSupplier nanoClock;
    private volatile CrossRequestBudgetTracker crossRequestTracker;
    /** BJG01: L1/L2 规划交付后、首次真实世界读取前立即回调注册依赖区块（含邻域裕量），消除采集期保护空窗。 */
    private volatile java.util.function.Consumer<Set<Long>> plannedChunksRegistrationCallback;

    private volatile ActiveCapture active;
    /** BEP03: 已发出取消/终止但后台 Worker 仍持有对象/临时内存的旧会话队列，Worker 退出后自动归零并移出。 */
    private final ConcurrentLinkedDeque<ActiveCapture> pendingWorkerReleaseCaptures = new ConcurrentLinkedDeque<>();
    private Stage lastTerminalStage = Stage.IDLE;
    private String lastTerminalReason = "";
    private CaptureDiagnosticsSnapshot lastDiagnostics;

    private static final class ActiveCapture {
        final long requestSeq;
        final RoadNetwork frozenNetwork;
        /** BEP01: Prepare 完成后的权威同步生成路网（用于 L2 规划与实际生成几何基准一致）。 */
        RoadNetwork l2GenerationNetwork;
        final RoadSystemConfig frozenConfig;
        final ICoordinateService frozenCoordinates;
        final ProductionContext initialContext;
        final RoadTerrainSnapshotIdentity baseIdentity;
        final RequestBudgetSession budgetSession;
        final RoadPreviewCancellationToken cancellationToken;
        final Supplier<ProductionContext> liveContextSupplier;
        final BooleanSupplier externalRequestValidityCheck;
        final Function<SnapshotTerrainSampler, Map<String, Integer>> nodeElevationSolver;
        final boolean autoProceedToVolume;
        final boolean adaptiveSteps;
        /** BEP03: 正在后台 Worker 线程上执行的任务租约计数；> 0 时不得提前宣称全部内存预算已释放。 */
        final AtomicInteger inflightWorkerTasks = new AtomicInteger(0);
        volatile boolean terminated;
        volatile boolean budgetReleased;

        Stage stage = Stage.PENDING;
        String terminalReason = "";

        ColumnCapturePlan l1Plan;
        RoadColumnTerrainCaptureJob l1Job;
        CaptureOutcome<RoadColumnTerrainSnapshot> l1Outcome;
        SnapshotTerrainSampler l1Sampler;
        Map<String, Integer> solvedNodeElevations = Collections.emptyMap();
        /** BGE03: L1/L2 实际采集覆盖的区块键集合（与 RoadCorridorTerrainPrefetch.packChunkKey 同形）。 */
        final Set<Long> capturedChunkKeys = new LinkedHashSet<>();

        VolumeCapturePlan l2Plan;
        RoadVolumeTerrainCaptureJob l2Job;
        CaptureOutcome<RoadVolumeTerrainSnapshot> l2Outcome;
        SnapshotTerrainSampler finalSampler;

        long l1PlanNanos;
        long l2PlanNanos;

        ActiveCapture(
                long requestSeq,
                RoadNetwork frozenNetwork,
                RoadSystemConfig frozenConfig,
                ICoordinateService frozenCoordinates,
                ProductionContext initialContext,
                RequestBudgetSession budgetSession,
                RoadPreviewCancellationToken cancellationToken,
                Supplier<ProductionContext> liveContextSupplier,
                BooleanSupplier externalRequestValidityCheck,
                Function<SnapshotTerrainSampler, Map<String, Integer>> nodeElevationSolver,
                boolean autoProceedToVolume,
                boolean adaptiveSteps) {
            this.requestSeq = requestSeq;
            this.frozenNetwork = frozenNetwork;
            this.frozenConfig = frozenConfig;
            this.frozenCoordinates = frozenCoordinates;
            this.initialContext = initialContext;
            this.baseIdentity = RoadTerrainSnapshotIdentity.of(
                initialContext.worldSessionKey(),
                initialContext.dimensionId(),
                initialContext.currentTerrainEpoch(),
                frozenCoordinates,
                true,
                true);
            this.budgetSession = budgetSession;
            this.cancellationToken = cancellationToken;
            this.liveContextSupplier = liveContextSupplier;
            this.externalRequestValidityCheck = externalRequestValidityCheck;
            this.nodeElevationSolver = nodeElevationSolver;
            this.autoProceedToVolume = autoProceedToVolume;
            this.adaptiveSteps = adaptiveSteps;
        }
    }

    public RoadTerrainCaptureCoordinator(
            RoadPreviewAsyncExecutor executor,
            RoadTerrainMemoryBudget memoryBudget,
            StepBudgetConfig stepBudget,
            LongSupplier nanoClock) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.memoryBudget = memoryBudget != null ? memoryBudget : RoadTerrainMemoryBudget.DEFAULT;
        this.stepBudget = stepBudget != null ? stepBudget : StepBudgetConfig.DEFAULT;
        this.nanoClock = nanoClock != null ? nanoClock : System::nanoTime;
    }

    public RoadTerrainCaptureCoordinator(RoadPreviewAsyncExecutor executor) {
        this(executor, RoadTerrainMemoryBudget.DEFAULT, StepBudgetConfig.DEFAULT, System::nanoTime);
    }

    /** BGE01: 绑定跨请求内存重叠追踪器。 */
    public void attachCrossRequestTracker(CrossRequestBudgetTracker tracker) {
        this.crossRequestTracker = tracker;
        if (tracker != null) {
            tracker.register(this);
        }
    }

    /** BJG01: 绑定规划交付即刻注册回调（在进入 COLUMN_CAPTURING / VOLUME_CAPTURING 之前立即注册）。 */
    public void setPlannedChunksRegistrationCallback(java.util.function.Consumer<Set<Long>> callback) {
        this.plannedChunksRegistrationCallback = callback;
    }

    /**
     * BGE01: 为消费 L1/L2 快照的外部后台任务（标高求解、Edges、Junctions、聚合）申请资源租约。
     * 若当前无活跃采集会话或已终止，返回 {@code null}。
     */
    public SnapshotConsumerLease acquireSnapshotConsumerLease(String consumerTag) {
        ActiveCapture c = this.active;
        if (c == null || c.terminated || isTerminal(c.stage)) {
            return null;
        }
        c.inflightWorkerTasks.incrementAndGet();
        if (c.terminated || isTerminal(c.stage)) {
            onWorkerTaskExited(c);
            return null;
        }
        CrossRequestBudgetTracker tracker = this.crossRequestTracker;
        if (tracker != null) {
            tracker.sampleOverlap();
        }
        return new SnapshotConsumerLease(this, c, consumerTag);
    }

    /** BGE01: 返回当前仍在途的 Worker 任务与外部快照消费者租约总数。 */
    public int activeSnapshotConsumerLeaseCount() {
        int total = active != null ? Math.max(0, active.inflightWorkerTasks.get()) : 0;
        for (ActiveCapture pending : pendingWorkerReleaseCaptures) {
            if (pending != active) {
                total += Math.max(0, pending.inflightWorkerTasks.get());
            }
        }
        return total;
    }

    /** BGE03: 返回 L1/L2 实际采集覆盖的区块键只读集合（与 {@code RoadCorridorTerrainPrefetch.packChunkKey} 同形）。 */
    public Set<Long> capturedChunkKeys() {
        ActiveCapture c = this.active;
        if (c == null || c.capturedChunkKeys.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(c.capturedChunkKeys);
    }

    /**
     * TSC01 / TSC05: 生产预览任务专用入口。
     * <p>
     * 严格复用已有 {@link RoadPreviewRequest}、{@code requestSeq}、{@code CancellationToken} 与八维有效性门禁，
     * 绝不独立创建第二套预览请求身份，也绝不在控制线程同步执行标高求解（固定在 {@code COLUMN_READY} 暂停，
     * 交由调用方通过 {@code RoadPreviewAsyncExecutor} 提交后台 Prepare 任务）。
     */
    public long startCaptureForRequest(
            RoadPreviewRequest request,
            RoadNetwork preparedTopologyNetwork,
            Supplier<ProductionContext> liveContextSupplier,
            BooleanSupplier externalRequestValidityCheck) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(preparedTopologyNetwork, "preparedTopologyNetwork");
        Objects.requireNonNull(liveContextSupplier, "liveContextSupplier");

        if (active != null && !isTerminal(active.stage)) {
            terminateActive(Stage.CANCELLED, "superseded-by-newer-request");
        }

        ICoordinateService frozenCoords = RoadPreviewRequest.requireFrozenCoordinateService(request.coordinateSnapshot());
        ProductionContext initialCtx = liveContextSupplier.get();
        if (initialCtx == null || !initialCtx.isCompleteAndValid()) {
            this.active = null;
            this.lastTerminalStage = Stage.INVALIDATED;
            this.lastTerminalReason = "invalid-initial-production-context";
            return -1L;
        }
        String actualProjFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(frozenCoords);
        if (!Objects.equals(actualProjFp, initialCtx.currentProjectionFingerprint())) {
            this.active = null;
            this.lastTerminalStage = Stage.INVALIDATED;
            this.lastTerminalReason = "initial-projection-fingerprint-mismatch";
            return -1L;
        }
        if (externalRequestValidityCheck != null && !externalRequestValidityCheck.getAsBoolean()) {
            this.active = null;
            this.lastTerminalStage = Stage.INVALIDATED;
            this.lastTerminalReason = "request-already-invalid";
            return -1L;
        }

        long seq = request.requestSeq();
        RoadPreviewCancellationToken token = request.cancellationToken();
        RequestBudgetSession budgetSession = memoryBudget.newRequestSession();
        ActiveCapture capture = new ActiveCapture(
            seq,
            preparedTopologyNetwork,
            request.configSnapshotCopy(),
            frozenCoords,
            initialCtx,
            budgetSession,
            token,
            liveContextSupplier,
            externalRequestValidityCheck,
            null,
            false,
            true);
        this.active = capture;
        this.lastTerminalStage = Stage.PENDING;
        this.lastTerminalReason = "";

        capture.stage = Stage.COLUMN_PLANNING;
        boolean accepted = submitTrackedWorkerTask(
            capture,
            tok -> RoadTerrainCapturePlan.planColumnsWithBudget(
                capture.frozenNetwork,
                capture.frozenCoordinates,
                capture.frozenConfig,
                capture.budgetSession,
                tok),
            completed -> onColumnPlanDelivered(capture, completed));
        if (!accepted) {
            terminate(capture, Stage.CANCELLED, "executor-rejected-l1-plan");
        }
        return seq;
    }

    /**
     * 离线/独立采集测试便利入口（生产预览任务请统一使用 {@link #startCaptureForRequest}）。
     */
    public long startCapture(
            RoadNetwork liveNetwork,
            RoadSystemConfig liveConfig,
            ICoordinateService liveCoordinates,
            Supplier<ProductionContext> liveContextSupplier,
            Function<SnapshotTerrainSampler, Map<String, Integer>> nodeElevationSolver,
            boolean autoProceedToVolume) {
        Objects.requireNonNull(liveNetwork, "liveNetwork");
        Objects.requireNonNull(liveConfig, "liveConfig");
        Objects.requireNonNull(liveCoordinates, "liveCoordinates");
        Objects.requireNonNull(liveContextSupplier, "liveContextSupplier");

        if (active != null && !isTerminal(active.stage)) {
            terminateActive(Stage.CANCELLED, "superseded-by-newer-request");
        }

        ICoordinateService frozenCoords = RoadPreviewRequest.requireFrozenCoordinateService(liveCoordinates);
        ProductionContext initialCtx = liveContextSupplier.get();
        if (initialCtx == null || !initialCtx.isCompleteAndValid()) {
            this.active = null;
            this.lastTerminalStage = Stage.INVALIDATED;
            this.lastTerminalReason = "invalid-initial-production-context";
            return -1L;
        }
        String actualProjFp = RoadTerrainSnapshotIdentity.projectionFingerprintOf(frozenCoords);
        if (!Objects.equals(actualProjFp, initialCtx.currentProjectionFingerprint())) {
            this.active = null;
            this.lastTerminalStage = Stage.INVALIDATED;
            this.lastTerminalReason = "initial-projection-fingerprint-mismatch";
            return -1L;
        }

        long seq = executor.nextRequestSeq();
        RoadPreviewCancellationToken token = new RoadPreviewCancellationToken();
        RequestBudgetSession budgetSession = memoryBudget.newRequestSession();
        ActiveCapture capture = new ActiveCapture(
            seq,
            liveNetwork.snapshot(),
            liveConfig.copyForSnapshot(),
            frozenCoords,
            initialCtx,
            budgetSession,
            token,
            liveContextSupplier,
            null,
            nodeElevationSolver,
            autoProceedToVolume,
            false);
        this.active = capture;
        this.lastTerminalStage = Stage.PENDING;
        this.lastTerminalReason = "";

        // B2-03: 立即将纯几何 L1 规划提交到后台 Worker（绝不访问实时 World）
        capture.stage = Stage.COLUMN_PLANNING;
        boolean accepted = submitTrackedWorkerTask(
            capture,
            tok -> RoadTerrainCapturePlan.planColumnsWithBudget(
                capture.frozenNetwork,
                capture.frozenCoordinates,
                capture.frozenConfig,
                capture.budgetSession,
                tok),
            completed -> onColumnPlanDelivered(capture, completed));
        if (!accepted) {
            terminate(capture, Stage.CANCELLED, "executor-rejected-l1-plan");
        }
        return seq;
    }

    /** 显式取消当前捕获任务并立即释放全部 Builder、计划与旧快照引用。 */
    public void cancelCurrent(String reason) {
        if (active != null && !isTerminal(active.stage)) {
            terminateActive(Stage.CANCELLED, reason != null ? reason : "user-cancelled");
        }
    }

    /** 显式通知外部地形/配置/世界变更，保守失效当前捕获任务并释放资源。 */
    public void invalidateCurrent(String reason) {
        if (active != null && !isTerminal(active.stage)) {
            terminateActive(Stage.INVALIDATED, reason != null ? reason : "terrain-or-config-changed");
        }
    }

    /**
     * TSC06: 仅在指定客户端控制线程消费后台交付槽位（不触碰实时 World）。
     */
    public void drainControlThreadDeliveries() {
        executor.drainMainThreadDeliveries();
    }

    /**
     * TSC06: 仅在世界所属线程推进分帧地形采集（不跨线程消费执行器交付槽位）。
     */
    public Stage stepWorldCaptureOnly(TerrainSampler liveWorldSampler, VoxelFlagsReader optionalVolumeReader) {
        ActiveCapture c = this.active;
        if (c == null) {
            return lastTerminalStage;
        }
        if (isTerminal(c.stage)) {
            return c.stage;
        }
        if (!isContextStillValid(c)) {
            terminate(c, Stage.INVALIDATED, "world-context-changed-during-tick");
            return c.stage;
        }

        if (c.stage == Stage.COLUMN_CAPTURING) {
            Objects.requireNonNull(liveWorldSampler, "liveWorldSampler");
            if (c.l1Job == null) {
                // TSC03: 直接消费后台预构建的 packedColumnKeys，世界线程 O(1) 初始化
                c.l1Job = new RoadColumnTerrainCaptureJob(
                    liveWorldSampler,
                    c.frozenCoordinates,
                    c.l1Plan.packedColumnKeys(),
                    c.baseIdentity,
                    c.budgetSession,
                    c.cancellationToken);
            }
            var stepRes = c.adaptiveSteps
                ? c.l1Job.stepAdaptive(
                    stepBudget.columnTimeBudgetNanos(),
                    stepBudget.columnMaxUnitsPerStep(),
                    nanoClock,
                    () -> isContextStillValid(c))
                : c.l1Job.step(
                    stepBudget.columnTimeBudgetNanos(),
                    stepBudget.columnMaxUnitsPerStep(),
                    nanoClock,
                    () -> isContextStillValid(c));
            switch (stepRes.status()) {
                case IN_PROGRESS -> {
                    return c.stage;
                }
                case CANCELLED -> {
                    terminate(c, Stage.CANCELLED, stepRes.detail());
                    return c.stage;
                }
                case INVALIDATED -> {
                    terminate(c, Stage.INVALIDATED, stepRes.detail());
                    return c.stage;
                }
                case BUDGET_EXCEEDED -> {
                    terminate(c, Stage.BUDGET_EXCEEDED, stepRes.detail());
                    return c.stage;
                }
                case READY_TO_FREEZE -> {
                    if (!isContextStillValid(c)) {
                        terminate(c, Stage.INVALIDATED, "context-invalidated-before-l1-freeze");
                        return c.stage;
                    }
                    var frozenData = c.l1Job.sealForBackgroundFingerprint();
                    c.l1Plan = null;
                    c.budgetSession.releaseL1PlanBytes();
                    c.stage = Stage.COLUMN_VALIDATING;
                    boolean accepted = submitTrackedWorkerTask(
                        c,
                        tok -> frozenData.finalizeSnapshot(),
                        completed -> onColumnFinalized(c, completed));
                    if (!accepted) {
                        terminate(c, Stage.CANCELLED, "executor-rejected-l1-finalize");
                    }
                    return c.stage;
                }
            }
        } else if (c.stage == Stage.VOLUME_CAPTURING) {
            Objects.requireNonNull(liveWorldSampler, "liveWorldSampler");
            if (c.l2Job == null) {
                // TSC03: 直接消费后台预规范化的 VolumeCapturePlan，世界线程 O(1) 初始化
                c.l2Job = new RoadVolumeTerrainCaptureJob(
                    liveWorldSampler,
                    c.l2Plan,
                    c.baseIdentity,
                    c.budgetSession,
                    c.cancellationToken,
                    optionalVolumeReader != null
                        ? optionalVolumeReader
                        : RoadTerrainSnapshotDiagnostics.fromTerrainSampler(liveWorldSampler));
            }
            var stepRes = c.adaptiveSteps
                ? c.l2Job.stepAdaptive(
                    stepBudget.volumeTimeBudgetNanos(),
                    stepBudget.volumeMaxVoxelsPerStep(),
                    nanoClock,
                    () -> isContextStillValid(c))
                : c.l2Job.step(
                    stepBudget.volumeTimeBudgetNanos(),
                    stepBudget.volumeMaxVoxelsPerStep(),
                    nanoClock,
                    () -> isContextStillValid(c));
            switch (stepRes.status()) {
                case IN_PROGRESS -> {
                    return c.stage;
                }
                case CANCELLED -> {
                    terminate(c, Stage.CANCELLED, stepRes.detail());
                    return c.stage;
                }
                case INVALIDATED -> {
                    terminate(c, Stage.INVALIDATED, stepRes.detail());
                    return c.stage;
                }
                case BUDGET_EXCEEDED -> {
                    terminate(c, Stage.BUDGET_EXCEEDED, stepRes.detail());
                    return c.stage;
                }
                case READY_TO_FREEZE -> {
                    if (!isContextStillValid(c)) {
                        terminate(c, Stage.INVALIDATED, "context-invalidated-before-l2-freeze");
                        return c.stage;
                    }
                    var frozenData = c.l2Job.sealForBackgroundFingerprint();
                    c.l2Plan = null;
                    c.budgetSession.releaseL2PlanBytes();
                    c.stage = Stage.VOLUME_VALIDATING;
                    boolean accepted = submitTrackedWorkerTask(
                        c,
                        tok -> frozenData.finalizeSnapshot(),
                        completed -> onVolumeFinalized(c, completed));
                    if (!accepted) {
                        terminate(c, Stage.CANCELLED, "executor-rejected-l2-finalize");
                    }
                    return c.stage;
                }
            }
        }
        return c.stage;
    }

    /**
     * 仅在「客户端控制线程 == 客户端世界采集线程」时使用的便捷单线程 Tick 入口。
     */
    public Stage tickWorldCapture(TerrainSampler liveWorldSampler, VoxelFlagsReader optionalVolumeReader) {
        drainControlThreadDeliveries();
        return stepWorldCaptureOnly(liveWorldSampler, optionalVolumeReader);
    }

    /**
     * BEP01: 生产入口——使用后台 {@link RoadNetworkGenerator.PreparedElevationResult}（同时携带权威
     * {@code synchronizedGenerationNetwork} 与 {@code nodeElevations}）启动 L2 规划与采集，
     * 保证 L2 采集范围与实际生成使用完全一致的同步几何基准。
     */
    public boolean beginVolumeStage(RoadNetworkGenerator.PreparedElevationResult preparedElevation) {
        ActiveCapture c = this.active;
        if (c == null || c.stage != Stage.COLUMN_READY || preparedElevation == null) {
            return false;
        }
        if (!isContextStillValid(c)) {
            terminate(c, Stage.INVALIDATED, "context-invalidated-before-l2-plan");
            return false;
        }
        c.l2GenerationNetwork = preparedElevation.synchronizedGenerationNetwork() != null
            ? preparedElevation.synchronizedGenerationNetwork().snapshot()
            : c.frozenNetwork;
        c.solvedNodeElevations = preparedElevation.nodeElevations() != null
            ? Map.copyOf(preparedElevation.nodeElevations())
            : Collections.emptyMap();
        submitVolumePlan(c);
        return true;
    }

    /**
     * 当 {@code autoProceedToVolume == false} 且处于 {@code COLUMN_READY} 时，
     * 由控制线程显式触发 L2 后台规划与采集（兼容旧测试调用）。
     */
    public boolean beginVolumeStage(Map<String, Integer> solvedNodeElevations) {
        ActiveCapture c = this.active;
        if (c == null || c.stage != Stage.COLUMN_READY) {
            return false;
        }
        if (!isContextStillValid(c)) {
            terminate(c, Stage.INVALIDATED, "context-invalidated-before-l2-plan");
            return false;
        }
        c.l2GenerationNetwork = c.frozenNetwork;
        c.solvedNodeElevations = solvedNodeElevations != null
            ? Map.copyOf(solvedNodeElevations)
            : Collections.emptyMap();
        submitVolumePlan(c);
        return true;
    }

    public Stage stage() {
        return active != null ? active.stage : lastTerminalStage;
    }

    public String terminalReason() {
        return active != null ? active.terminalReason : lastTerminalReason;
    }

    public long activeRequestSeq() {
        return active != null ? active.requestSeq : -1L;
    }

    /** TSF11 / TSC04: 消费一级快照前必须重新检查实时上下文与请求有效性。 */
    public SnapshotTerrainSampler validatedColumnSamplerOrNull() {
        ActiveCapture c = this.active;
        if (c == null || (c.stage != Stage.COLUMN_READY && c.stage != Stage.GENERATION_READY)) {
            return null;
        }
        if (!isContextStillValid(c)) {
            terminate(c, Stage.INVALIDATED, "context-changed-before-l1-consume");
            return null;
        }
        return c.l1Sampler;
    }

    public CaptureDiagnosticsSnapshot lastDiagnosticsSnapshot() {
        return lastDiagnostics;
    }

    /** TSC02: 预览消费完成（不再需要快照）后释放实时内存预算与大对象引用，保留轻量诊断摘要。 */
    public void releaseCompletedSession() {
        ActiveCapture c = this.active;
        if (c == null) {
            return;
        }
        this.lastDiagnostics = new CaptureDiagnosticsSnapshot(
            c.requestSeq,
            c.stage,
            c.l1PlanNanos,
            c.l2PlanNanos,
            c.l1Job != null ? c.l1Job.snapshotStats() : null,
            c.l2Job != null ? c.l2Job.snapshotStats() : null,
            c.budgetSession.peakEstimatedBytes());
        if (c.l1Job != null) {
            c.l1Job.abortAndRelease();
            c.l1Job = null;
        }
        if (c.l2Job != null) {
            c.l2Job.abortAndRelease();
            c.l2Job = null;
        }
        c.l1Plan = null;
        c.l2Plan = null;
        c.l1Outcome = null;
        c.l2Outcome = null;
        c.l1Sampler = null;
        c.finalSampler = null;
        c.solvedNodeElevations = Collections.emptyMap();
        c.terminated = true;
        // BGE01: 若仍有外部消费者租约未归还，保留预算占位直至最后消费者退出
        if (c.inflightWorkerTasks.get() <= 0) {
            c.budgetSession.releaseAllLiveBytes();
            c.budgetReleased = true;
            pendingWorkerReleaseCaptures.remove(c);
        } else {
            if (!pendingWorkerReleaseCaptures.contains(c)) {
                pendingWorkerReleaseCaptures.add(c);
            }
            if (c.inflightWorkerTasks.get() <= 0) {
                c.budgetSession.releaseAllLiveBytes();
                c.budgetReleased = true;
                pendingWorkerReleaseCaptures.remove(c);
            }
        }
        this.active = null;
        CrossRequestBudgetTracker tracker = this.crossRequestTracker;
        if (tracker != null) {
            tracker.sampleOverlap();
            tracker.pruneReleased();
        }
    }

    /** TSF04 / TSF09: 仅当处于 {@code GENERATION_READY} 且仍有效时返回已通过门禁的完整两级采样器。 */
    public SnapshotTerrainSampler validatedGenerationSamplerOrNull() {
        ActiveCapture c = this.active;
        if (c == null || c.stage != Stage.GENERATION_READY) {
            return null;
        }
        if (!isContextStillValid(c)) {
            terminate(c, Stage.INVALIDATED, "context-changed-before-consume");
            return null;
        }
        return c.finalSampler;
    }

    public RequestBudgetSession activeBudgetSessionOrNull() {
        return active != null ? active.budgetSession : null;
    }

    /** TSC02 / BEP03: 返回当前协调器（含尚未退出 Worker 的旧会话）持有的真实内存预算占用。 */
    public long currentLiveBudgetBytes() {
        long total = active != null ? active.budgetSession.currentEstimatedBytes() : 0L;
        for (ActiveCapture pending : pendingWorkerReleaseCaptures) {
            if (pending != active) {
                total += pending.budgetSession.currentEstimatedBytes();
            }
        }
        return total;
    }

    /** BEP03: 当前是否仍有已提交到 Worker 线程尚未退出的后台采集/规划任务。 */
    public boolean hasInflightWorkerTasks() {
        if (active != null && active.inflightWorkerTasks.get() > 0) {
            return true;
        }
        for (ActiveCapture pending : pendingWorkerReleaseCaptures) {
            if (pending.inflightWorkerTasks.get() > 0) {
                return true;
            }
        }
        return false;
    }

    /** BEP03: 最近终止的会话是否已真正完成 Worker 退出与内存预算归零。 */
    public boolean isBudgetReleased() {
        return currentLiveBudgetBytes() == 0L && !hasInflightWorkerTasks();
    }

    public RoadColumnTerrainCaptureJob activeColumnJobOrNull() {
        return active != null ? active.l1Job : null;
    }

    public RoadVolumeTerrainCaptureJob activeVolumeJobOrNull() {
        return active != null ? active.l2Job : null;
    }

    public long lastL1PlanNanos() {
        return active != null ? active.l1PlanNanos : 0L;
    }

    public long lastL2PlanNanos() {
        return active != null ? active.l2PlanNanos : 0L;
    }

    /**
     * B2-08: 最小用户反馈文案（沿用现有预览进度区，绝不向普通用户暴露内部区块段数量、哈希或内存调试细节）。
     */
    public String userStatusMessage() {
        return switch (stage()) {
            case IDLE -> "";
            case PENDING, COLUMN_PLANNING, VOLUME_PLANNING -> "正在分析道路范围";
            case COLUMN_CAPTURING, VOLUME_CAPTURING -> "正在读取地形";
            case COLUMN_VALIDATING, COLUMN_READY -> "正在计算纵断面";
            case VOLUME_VALIDATING -> "正在准备道路";
            case GENERATION_READY -> "";
            case INVALIDATED -> "地形已变化，请重新生成";
            case UNLOADED_CHUNK -> "存在尚未加载的区块";
            case BUDGET_EXCEEDED -> "道路范围过大";
            case CANCELLED, FAILED -> "";
        };
    }

    private void onColumnPlanDelivered(
            ActiveCapture c,
            RoadPreviewAsyncExecutor.CompletedTask<CaptureOutcome<ColumnCapturePlan>> completed) {
        if (c != this.active || isTerminal(c.stage)) {
            c.budgetSession.releaseAllLiveBytes();
            return;
        }
        if (completed.cancelled()) {
            terminate(c, Stage.CANCELLED, "l1-plan-cancelled");
            return;
        }
        if (completed.failure() != null) {
            terminate(c, Stage.FAILED, completed.failure().getMessage());
            return;
        }
        if (!isContextStillValid(c)) {
            terminate(c, Stage.INVALIDATED, "context-changed-during-l1-plan");
            return;
        }
        CaptureOutcome<ColumnCapturePlan> outcome = completed.result();
        if (outcome == null || !outcome.isCaptureFinished()) {
            if (outcome != null && outcome.isBudgetExceeded()) {
                terminate(c, Stage.BUDGET_EXCEEDED, outcome.reason());
            } else if (outcome != null && outcome.isCancelled()) {
                terminate(c, Stage.CANCELLED, outcome.reason());
            } else {
                terminate(c, Stage.FAILED, "l1-plan-incomplete");
            }
            return;
        }
        c.l1Plan = outcome.snapshot();
        c.l1PlanNanos = c.l1Plan.planNanos();
        // BJG01: 纳入 L1 采集区块及其 1-chunk 邻域（覆盖自然树木等邻域方块分类查询），并在首次世界读取前立刻注册
        for (long colKey : c.l1Plan.columnKeys()) {
            addChunkWithNeighborMargin(
                c.capturedChunkKeys,
                RoadColumnTerrainSnapshot.unpackColumnX(colKey),
                RoadColumnTerrainSnapshot.unpackColumnZ(colKey));
        }
        notifyPlannedChunksRegistered(c);
        // B2-06: 计划在被 L1 捕获消费期间保持占用，不提前释放
        long livePlanBytes = (long) c.l1Plan.columnCount() * 64L + (long) c.l1Plan.uniqueTileCount() * 48L;
        c.budgetSession.releasePlanTempBytes();
        if (!c.budgetSession.updateL1PlanBytes(livePlanBytes)) {
            terminate(c, Stage.BUDGET_EXCEEDED, "l1-live-plan-exceeded-budget");
            return;
        }
        c.stage = Stage.COLUMN_CAPTURING;
    }

    private void onColumnFinalized(
            ActiveCapture c,
            RoadPreviewAsyncExecutor.CompletedTask<CaptureOutcome<RoadColumnTerrainSnapshot>> completed) {
        if (c != this.active || isTerminal(c.stage)) {
            c.budgetSession.releaseAllLiveBytes();
            return;
        }
        if (completed.cancelled()) {
            terminate(c, Stage.CANCELLED, "l1-finalize-cancelled");
            return;
        }
        if (completed.failure() != null) {
            terminate(c, Stage.FAILED, completed.failure().getMessage());
            return;
        }
        CaptureOutcome<RoadColumnTerrainSnapshot> outcome = completed.result();
        if (outcome == null || !outcome.isCaptureFinished()) {
            if (outcome != null && outcome.isBudgetExceeded()) {
                terminate(c, Stage.BUDGET_EXCEEDED, outcome.reason());
            } else if (outcome != null && outcome.isCancelled()) {
                terminate(c, Stage.CANCELLED, outcome.reason());
            } else {
                terminate(c, Stage.FAILED, "l1-finalize-failed");
            }
            return;
        }
        c.l1Outcome = outcome;

        ProductionContext nowCtx = c.liveContextSupplier.get();
        Evaluation eval = RoadTerrainSnapshotReadiness.evaluateAndCreateColumnSampler(
            c.l1Outcome, c.frozenCoordinates, c.budgetSession, c.cancellationToken, nowCtx);
        if (!eval.isColumnReady()) {
            terminate(c, mapReadinessFailure(eval.status()), eval.detail());
            return;
        }
        c.l1Sampler = eval.validatedSampler();
        c.stage = Stage.COLUMN_READY;

        if (c.autoProceedToVolume) {
            if (c.nodeElevationSolver != null) {
                try {
                    Map<String, Integer> solved = c.nodeElevationSolver.apply(c.l1Sampler);
                    c.solvedNodeElevations = solved != null ? Map.copyOf(solved) : Collections.emptyMap();
                } catch (RuntimeException e) {
                    terminate(c, Stage.FAILED, "elevation-solve-failed: " + e.getMessage());
                    return;
                }
            }
            submitVolumePlan(c);
        }
    }

    private void submitVolumePlan(ActiveCapture c) {
        c.stage = Stage.VOLUME_PLANNING;
        RoadNetwork l2Network = c.l2GenerationNetwork != null ? c.l2GenerationNetwork : c.frozenNetwork;
        boolean accepted = submitTrackedWorkerTask(
            c,
            tok -> RoadTerrainCapturePlan.planVolumesWithBudget(
                l2Network,
                c.solvedNodeElevations,
                c.frozenCoordinates,
                c.frozenConfig,
                c.l1Outcome.snapshot(),
                c.budgetSession,
                tok),
            completed -> onVolumePlanDelivered(c, completed));
        if (!accepted) {
            terminate(c, Stage.CANCELLED, "executor-rejected-l2-plan");
        }
    }

    private <T> boolean submitTrackedWorkerTask(
            ActiveCapture c,
            Function<RoadPreviewCancellationToken, T> task,
            java.util.function.Consumer<RoadPreviewAsyncExecutor.CompletedTask<T>> delivery) {
        c.inflightWorkerTasks.incrementAndGet();
        boolean accepted = executor.submitLatest(
            c.requestSeq,
            c.cancellationToken,
            task,
            delivery,
            () -> onWorkerTaskExited(c));
        if (!accepted) {
            onWorkerTaskExited(c);
        }
        return accepted;
    }

    private void onWorkerTaskExited(ActiveCapture c) {
        if (c.inflightWorkerTasks.decrementAndGet() <= 0 && c.terminated) {
            c.budgetSession.releaseAllLiveBytes();
            c.budgetReleased = true;
            pendingWorkerReleaseCaptures.remove(c);
        }
        CrossRequestBudgetTracker tracker = this.crossRequestTracker;
        if (tracker != null) {
            tracker.sampleOverlap();
            tracker.pruneReleased();
        }
    }

    private void onVolumePlanDelivered(
            ActiveCapture c,
            RoadPreviewAsyncExecutor.CompletedTask<CaptureOutcome<VolumeCapturePlan>> completed) {
        if (c != this.active || isTerminal(c.stage)) {
            c.budgetSession.releaseAllLiveBytes();
            return;
        }
        if (completed.cancelled()) {
            terminate(c, Stage.CANCELLED, "l2-plan-cancelled");
            return;
        }
        if (completed.failure() != null) {
            terminate(c, Stage.FAILED, completed.failure().getMessage());
            return;
        }
        if (!isContextStillValid(c)) {
            terminate(c, Stage.INVALIDATED, "context-changed-during-l2-plan");
            return;
        }
        CaptureOutcome<VolumeCapturePlan> outcome = completed.result();
        if (outcome == null || !outcome.isCaptureFinished()) {
            if (outcome != null && outcome.isBudgetExceeded()) {
                terminate(c, Stage.BUDGET_EXCEEDED, outcome.reason());
            } else if (outcome != null && outcome.isCancelled()) {
                terminate(c, Stage.CANCELLED, outcome.reason());
            } else {
                terminate(c, Stage.FAILED, "l2-plan-incomplete");
            }
            return;
        }
        c.l2Plan = outcome.snapshot();
        c.l2PlanNanos = c.l2Plan.planNanos();
        // BJG01: 纳入 L2 采集区块及其 1-chunk 邻域，并在进入 VOLUME_CAPTURING 首次世界读取前立刻注册
        for (RoadVolumeTerrainSnapshot.ColumnYRange range : c.l2Plan.columnRanges()) {
            addChunkWithNeighborMargin(c.capturedChunkKeys, range.worldX(), range.worldZ());
        }
        notifyPlannedChunksRegistered(c);
        long livePlanBytes = (long) c.l2Plan.columnRanges().size() * 96L
            + (long) c.l2Plan.uniqueSectionCount() * 48L;
        c.budgetSession.releasePlanTempBytes();
        if (!c.budgetSession.updateL2PlanBytes(livePlanBytes)) {
            terminate(c, Stage.BUDGET_EXCEEDED, "l2-live-plan-exceeded-budget");
            return;
        }
        c.stage = Stage.VOLUME_CAPTURING;
    }

    private void onVolumeFinalized(
            ActiveCapture c,
            RoadPreviewAsyncExecutor.CompletedTask<CaptureOutcome<RoadVolumeTerrainSnapshot>> completed) {
        if (c != this.active || isTerminal(c.stage)) {
            c.budgetSession.releaseAllLiveBytes();
            return;
        }
        if (completed.cancelled()) {
            terminate(c, Stage.CANCELLED, "l2-finalize-cancelled");
            return;
        }
        if (completed.failure() != null) {
            terminate(c, Stage.FAILED, completed.failure().getMessage());
            return;
        }
        CaptureOutcome<RoadVolumeTerrainSnapshot> outcome = completed.result();
        if (outcome == null || !outcome.isCaptureFinished()) {
            if (outcome != null && outcome.isBudgetExceeded()) {
                terminate(c, Stage.BUDGET_EXCEEDED, outcome.reason());
            } else if (outcome != null && outcome.isCancelled()) {
                terminate(c, Stage.CANCELLED, outcome.reason());
            } else {
                terminate(c, Stage.FAILED, "l2-finalize-failed");
            }
            return;
        }
        c.l2Outcome = outcome;

        ProductionContext nowCtx = c.liveContextSupplier.get();
        Evaluation eval = RoadTerrainSnapshotReadiness.evaluateAndCreateGenerationSampler(
            c.l1Outcome, c.l2Outcome, c.frozenCoordinates, c.budgetSession, c.cancellationToken, nowCtx);
        if (!eval.isGenerationReady()) {
            terminate(c, mapReadinessFailure(eval.status()), eval.detail());
            return;
        }
        c.finalSampler = eval.validatedSampler();
        c.stage = Stage.GENERATION_READY;
    }

    private boolean isContextStillValid(ActiveCapture c) {
        if (c.cancellationToken.isCancelled()) {
            return false;
        }
        if (c.externalRequestValidityCheck != null && !c.externalRequestValidityCheck.getAsBoolean()) {
            return false;
        }
        ProductionContext now = c.liveContextSupplier.get();
        if (now == null || !now.isCompleteAndValid()) {
            return false;
        }
        return Objects.equals(c.initialContext.worldSessionKey(), now.worldSessionKey())
            && Objects.equals(c.initialContext.dimensionId(), now.dimensionId())
            && c.initialContext.currentTerrainEpoch() == now.currentTerrainEpoch()
            && Objects.equals(c.initialContext.currentProjectionFingerprint(), now.currentProjectionFingerprint());
    }

    private void terminateActive(Stage stage, String reason) {
        if (active != null) {
            terminate(active, stage, reason);
        }
    }

    private void terminate(ActiveCapture c, Stage terminalStage, String reason) {
        c.stage = terminalStage;
        c.terminalReason = reason != null ? reason : terminalStage.name();
        c.cancellationToken.cancel(c.terminalReason);
        // TSC02: 先提取独立轻量诊断摘要，再彻底清除 l1Job/l2Job/Sampler/Reader/Plan/Snapshot 全部引用
        RoadColumnTerrainCaptureJob.StepStats l1Stats = c.l1Job != null ? c.l1Job.snapshotStats() : null;
        RoadVolumeTerrainCaptureJob.StepStats l2Stats = c.l2Job != null ? c.l2Job.snapshotStats() : null;
        if (c.l1Job != null) {
            if (!c.l1Job.isSealed() && !c.l1Job.isAborted()) {
                c.l1Job.abortAndRelease();
            } else {
                c.l1Job.abortAndRelease();
            }
            c.l1Job = null;
        }
        if (c.l2Job != null) {
            if (!c.l2Job.isSealed() && !c.l2Job.isAborted()) {
                c.l2Job.abortAndRelease();
            } else {
                c.l2Job.abortAndRelease();
            }
            c.l2Job = null;
        }
        if (c.l1Sampler != null) {
            c.l1Sampler.invalidate();
            c.l1Sampler = null;
        }
        if (c.finalSampler != null) {
            c.finalSampler.invalidate();
            c.finalSampler = null;
        }
        c.l1Plan = null;
        c.l2Plan = null;
        c.l1Outcome = null;
        c.l2Outcome = null;
        c.l2GenerationNetwork = null;
        c.solvedNodeElevations = Collections.emptyMap();
        long peakBytes = c.budgetSession.peakEstimatedBytes();
        c.terminated = true;
        // BEP03 / BGE01: 区分“取消信号发出”与“Worker/消费者实际退出并释放大对象”；
        // 仅当全部 Worker 任务与快照消费者租约归零时才释放预算，否则保留快照内存占位，等最后退出者归零。
        if (c.inflightWorkerTasks.get() <= 0) {
            c.budgetSession.releaseAllLiveBytes();
            c.budgetReleased = true;
            pendingWorkerReleaseCaptures.remove(c);
        } else {
            c.budgetSession.releaseL1PlanBytes();
            c.budgetSession.releaseL2PlanBytes();
            if (!pendingWorkerReleaseCaptures.contains(c)) {
                pendingWorkerReleaseCaptures.add(c);
            }
            // 双检防止在添加期间 Worker 刚好退出
            if (c.inflightWorkerTasks.get() <= 0) {
                c.budgetSession.releaseAllLiveBytes();
                c.budgetReleased = true;
                pendingWorkerReleaseCaptures.remove(c);
            }
        }
        CrossRequestBudgetTracker tracker = this.crossRequestTracker;
        if (tracker != null) {
            tracker.sampleOverlap();
            tracker.pruneReleased();
        }
        if (c == this.active) {
            this.lastTerminalStage = terminalStage;
            this.lastTerminalReason = c.terminalReason;
            this.lastDiagnostics = new CaptureDiagnosticsSnapshot(
                c.requestSeq, terminalStage, c.l1PlanNanos, c.l2PlanNanos, l1Stats, l2Stats, peakBytes);
        }
    }

    private static Stage mapReadinessFailure(ReadinessStatus status) {
        return switch (status) {
            case COVERAGE_INCOMPLETE -> Stage.UNLOADED_CHUNK;
            case BUDGET_EXCEEDED -> Stage.BUDGET_EXCEEDED;
            case REQUEST_CANCELLED -> Stage.CANCELLED;
            case TERRAIN_EPOCH_STALE, PROJECTION_STALE, IDENTITY_MISMATCH,
                 WORLD_IDENTITY_INVALID, PROJECTION_INVALID, SNAPSHOT_INVALIDATED -> Stage.INVALIDATED;
            default -> Stage.FAILED;
        };
    }

    private void notifyPlannedChunksRegistered(ActiveCapture c) {
        java.util.function.Consumer<Set<Long>> cb = this.plannedChunksRegistrationCallback;
        if (cb != null && c != null && !c.capturedChunkKeys.isEmpty()) {
            cb.accept(Set.copyOf(c.capturedChunkKeys));
        }
    }

    private static void addChunkWithNeighborMargin(Set<Long> out, int worldX, int worldZ) {
        int baseChunkX = worldX >> 4;
        int baseChunkZ = worldZ >> 4;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                out.add(com.plot.plugin.road.terrain.RoadCorridorTerrainPrefetch.packChunkKey(
                    (baseChunkX + dx) << 4, (baseChunkZ + dz) << 4));
            }
        }
    }

    private static boolean isTerminal(Stage s) {
        return s == Stage.CANCELLED
            || s == Stage.INVALIDATED
            || s == Stage.UNLOADED_CHUNK
            || s == Stage.BUDGET_EXCEEDED
            || s == Stage.FAILED;
    }
}
