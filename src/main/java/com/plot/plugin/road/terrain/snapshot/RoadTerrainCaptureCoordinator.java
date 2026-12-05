package com.plot.plugin.road.terrain.snapshot;

import com.plot.api.world.ICoordinateService;
import com.plot.core.terrain.TerrainSampler;
import com.plot.plugin.config.RoadSystemConfig;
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
import java.util.Map;
import java.util.Objects;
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

    private final RoadPreviewAsyncExecutor executor;
    private final RoadTerrainMemoryBudget memoryBudget;
    private final StepBudgetConfig stepBudget;
    private final LongSupplier nanoClock;

    private ActiveCapture active;
    private Stage lastTerminalStage = Stage.IDLE;
    private String lastTerminalReason = "";

    private static final class ActiveCapture {
        final long requestSeq;
        final RoadNetwork frozenNetwork;
        final RoadSystemConfig frozenConfig;
        final ICoordinateService frozenCoordinates;
        final ProductionContext initialContext;
        final RoadTerrainSnapshotIdentity baseIdentity;
        final RequestBudgetSession budgetSession;
        final RoadPreviewCancellationToken cancellationToken;
        final Supplier<ProductionContext> liveContextSupplier;
        final Function<SnapshotTerrainSampler, Map<String, Integer>> nodeElevationSolver;
        final boolean autoProceedToVolume;

        Stage stage = Stage.PENDING;
        String terminalReason = "";

        ColumnCapturePlan l1Plan;
        RoadColumnTerrainCaptureJob l1Job;
        CaptureOutcome<RoadColumnTerrainSnapshot> l1Outcome;
        SnapshotTerrainSampler l1Sampler;
        Map<String, Integer> solvedNodeElevations = Collections.emptyMap();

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
                Function<SnapshotTerrainSampler, Map<String, Integer>> nodeElevationSolver,
                boolean autoProceedToVolume) {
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
            this.nodeElevationSolver = nodeElevationSolver;
            this.autoProceedToVolume = autoProceedToVolume;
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

    /**
     * 提交新的两级地形快照捕获请求；自动取消并释放旧请求，并立即在后台 Worker 启动 L1 范围规划。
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

        // 替换旧请求：先取消并释放旧请求所有 Builder/Plan/快照内存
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
            nodeElevationSolver,
            autoProceedToVolume);
        this.active = capture;
        this.lastTerminalStage = Stage.PENDING;
        this.lastTerminalReason = "";

        // B2-03: 立即将纯几何 L1 规划提交到后台 Worker（绝不访问实时 World）
        capture.stage = Stage.COLUMN_PLANNING;
        boolean accepted = executor.submitLatest(
            seq,
            token,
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
     * 在世界所属线程（客户端主线程或集成服线程）每 Tick 推进一次：
     * 1. 先消费后台已交付的规划/指纹结果（非阻塞）；
     * 2. 若正处于 {@code COLUMN_CAPTURING} 或 {@code VOLUME_CAPTURING}，执行单次受时间/工作单元预算约束的步进采集。
     */
    public Stage tickWorldCapture(TerrainSampler liveWorldSampler, VoxelFlagsReader optionalVolumeReader) {
        executor.drainMainThreadDeliveries();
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
                c.l1Job = new RoadColumnTerrainCaptureJob(
                    liveWorldSampler,
                    c.frozenCoordinates,
                    c.l1Plan.columnKeys(),
                    c.baseIdentity,
                    c.budgetSession,
                    c.cancellationToken);
            }
            var stepRes = c.l1Job.step(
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
                    // B2-04 & B2-06: 停止写入、零拷贝移交所有权给后台计算指纹；此时才释放 L1 计划引用
                    var frozenData = c.l1Job.sealForBackgroundFingerprint();
                    c.l1Plan = null;
                    c.budgetSession.releaseL1PlanBytes();
                    c.stage = Stage.COLUMN_VALIDATING;
                    boolean accepted = executor.submitLatest(
                        c.requestSeq,
                        c.cancellationToken,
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
                c.l2Job = new RoadVolumeTerrainCaptureJob(
                    liveWorldSampler,
                    c.l2Plan.columnRanges(),
                    c.baseIdentity,
                    c.budgetSession,
                    c.cancellationToken,
                    optionalVolumeReader != null
                        ? optionalVolumeReader
                        : RoadTerrainSnapshotDiagnostics.fromTerrainSampler(liveWorldSampler));
            }
            var stepRes = c.l2Job.step(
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
                    boolean accepted = executor.submitLatest(
                        c.requestSeq,
                        c.cancellationToken,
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
     * 当 {@code autoProceedToVolume == false} 且处于 {@code COLUMN_READY} 时，
     * 由控制线程显式触发 L2 后台规划与采集（供 B.3 接入异步标高求解后使用）。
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

    /** TSF11: 仅当处于 {@code COLUMN_READY} 或 {@code GENERATION_READY} 时返回已通过门禁的 L1 采样器。 */
    public SnapshotTerrainSampler validatedColumnSamplerOrNull() {
        ActiveCapture c = this.active;
        if (c == null || (c.stage != Stage.COLUMN_READY && c.stage != Stage.GENERATION_READY)) {
            return null;
        }
        return c.l1Sampler;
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
        boolean accepted = executor.submitLatest(
            c.requestSeq,
            c.cancellationToken,
            tok -> RoadTerrainCapturePlan.planVolumesWithBudget(
                c.frozenNetwork,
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
        if (c.l1Job != null && !c.l1Job.isSealed() && !c.l1Job.isAborted()) {
            c.l1Job.abortAndRelease();
        }
        if (c.l2Job != null && !c.l2Job.isSealed() && !c.l2Job.isAborted()) {
            c.l2Job.abortAndRelease();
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
        c.budgetSession.releaseAllLiveBytes();
        if (c == this.active) {
            this.lastTerminalStage = terminalStage;
            this.lastTerminalReason = c.terminalReason;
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

    private static boolean isTerminal(Stage s) {
        return s == Stage.CANCELLED
            || s == Stage.INVALIDATED
            || s == Stage.UNLOADED_CHUNK
            || s == Stage.BUDGET_EXCEEDED
            || s == Stage.FAILED;
    }
}
